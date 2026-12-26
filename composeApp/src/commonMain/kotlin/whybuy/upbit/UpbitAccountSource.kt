package whybuy.upbit

import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import whybuy.AccountSource
import whybuy.CryptoAccount
import whybuy.DomesticAccount
import whybuy.Holding
import whybuy.Market
import whybuy.OverseasAccount
import whybuy.Trade
import whybuy.TradePage
import whybuy.TradeSide
import whybuy.UPBIT_ACCOUNT
import whybuy.number
import whybuy.text

class UpbitAccountSource(private val client: UpbitClient) : AccountSource {
    override val markets = listOf(Market.CRYPTO)

    private var names: Map<String, String>? = null
    /** 끝난 주문은 바뀌지 않으므로 새로고침이나 기간 변경 때 다시 묻지 않는다. */
    private val finished = mutableMapOf<String, JsonObject>()

    /** 업비트는 계좌번호를 알려주지 않는다. 키로 잔고가 조회되는지만 확인한다. */
    override suspend fun accountNumber(): String {
        client.list(UpbitReadApi.BALANCES)
        return UPBIT_ACCOUNT
    }

    override suspend fun domestic(): DomesticAccount = throw UpbitException(null, "업비트에는 주식이 없습니다.")
    override suspend fun overseas(): OverseasAccount = throw UpbitException(null, "업비트에는 주식이 없습니다.")

    override suspend fun crypto(): CryptoAccount {
        val (cash, coins) = client.list(UpbitReadApi.BALANCES).partition { it.text("currency") == "KRW" }
        val owned = coins.filter { it.quantity() > 0 }
        val names = if (owned.isEmpty()) emptyMap() else names()
        val prices = if (owned.isEmpty()) emptyMap() else client
            .list(UpbitReadApi.TICKERS, mapOf("quote_currencies" to QUOTES.joinToString(",")))
            .associate { it.text("market") to it.number("trade_price") }
        fun won(symbol: String): Double? = if (symbol == "KRW") 1.0 else QUOTES.firstNotNullOfOrNull { quote ->
            val price = prices["$quote-$symbol"] ?: return@firstNotNullOfOrNull null
            // 원화 마켓에 없는 코인은 BTC나 USDT 가격을 원화로 바꾼다.
            if (quote == "KRW") price else prices["KRW-$quote"]?.let { price * it }
        }

        val (priced, unpriced) = owned.partition { won(it.text("currency")) != null }
        val holdings = priced.map { row ->
            val symbol = row.text("currency")
            val quantity = row.quantity()
            val current = won(symbol)!!
            // 입금받은 코인은 평균가가 0이다. 전액을 수익으로 보지 않고 손익을 비워 둔다.
            val average = row.number("avg_buy_price") * (won(row.text("unit_currency").ifBlank { "KRW" }) ?: 0.0)
            Holding(
                market = Market.CRYPTO,
                symbol = symbol,
                name = names[symbol] ?: symbol,
                quantity = quantity,
                averagePrice = average,
                currentPrice = current,
                value = current * quantity,
                profit = if (average > 0) (current - average) * quantity else 0.0,
                profitRate = if (average > 0) (current / average - 1) * 100 else 0.0,
                valueKrw = current * quantity,
            )
        }.sortedByDescending { it.value }
        return CryptoAccount(
            cash = cash.sumOf { it.quantity() },
            orderable = cash.sumOf { it.number("balance") },
            invested = holdings.sumOf { it.averagePrice * it.quantity },
            value = holdings.sumOf { it.value },
            profit = holdings.sumOf { it.profit },
            holdings = holdings,
            unpriced = unpriced.map { it.text("currency") },
        )
    }

    /** 주문에 묶인 수량도 가진 것이다. */
    private fun JsonObject.quantity() = number("balance") + number("locked")

    private suspend fun names(): Map<String, String> = names ?: client.list(UpbitReadApi.MARKETS)
        .associate { it.text("market").substringAfter('-') to it.text("korean_name") }
        .also { names = it }

    override suspend fun trades(market: Market, from: LocalDate, to: LocalDate): TradePage {
        if (market != Market.CRYPTO) return TradePage(emptyList(), truncated = false)
        // 한 번에 7일씩만 조회된다. 시작 시각만 보내면 그때부터 7일을 돌려준다.
        val weeks = generateSequence(from) { it.plus(DatePeriod(days = 7)) }.takeWhile { it <= to }.toList()
        val orders = linkedMapOf<String, JsonObject>()
        var truncated = false
        for (start in weeks.asReversed()) {
            if (orders.size > MAX_ORDERS) break
            val rows = client.list(
                UpbitReadApi.CLOSED_ORDERS,
                mapOf("start_time" to "${start}T00:00:00+09:00", "limit" to "$PAGE_SIZE", "order_by" to "desc"),
            )
            if (rows.size >= PAGE_SIZE) truncated = true
            // 일부만 체결된 뒤 취소된 주문도 체결된 만큼은 거래다.
            rows.filter { it.number("executed_volume") > 0 }.forEach { orders.getOrPut(it.text("uuid")) { it } }
        }
        if (orders.size > MAX_ORDERS) truncated = true
        val names = if (orders.isEmpty()) emptyMap() else names()
        val trades = orders.keys.take(MAX_ORDERS).mapNotNull { uuid ->
            // 주문 목록에는 체결 금액이 없어 주문마다 체결 내역을 읽는다.
            val order = finished[uuid]
                ?: client.single(UpbitReadApi.ORDER, mapOf("uuid" to uuid)).also { finished[uuid] = it }
            trade(order, names).also { if (it == null) truncated = true }
        }
        return TradePage(trades.sortedByDescending { it.first }.map { it.second }, truncated)
    }

    /** 체결 시각과 거래. 체결가를 알 수 없으면 null이다. */
    private fun trade(order: JsonObject, names: Map<String, String>): Pair<String, Trade>? {
        val fills = (order["trades"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        val filled = fills.sumOf { it.number("volume") }
        val price = when {
            filled > 0 -> fills.sumOf { it.number("funds") } / filled
            // 시장가 주문의 price는 단가가 아니라 주문 총액이다.
            order.text("ord_type") == "limit" -> order.number("price")
            else -> return null
        }
        val time = fills.maxOfOrNull { it.text("created_at") } ?: order.text("created_at")
        val (quote, symbol) = order.text("market").split('-', limit = 2).takeIf { it.size == 2 } ?: return null
        val side = when (order.text("side")) {
            "bid" -> TradeSide.BUY
            "ask" -> TradeSide.SELL
            else -> TradeSide.OTHER
        }
        val quantity = order.number("executed_volume")
        return time to Trade(
            market = Market.CRYPTO,
            date = time.take(10).replace("-", ""),
            number = order.text("uuid"),
            symbol = symbol,
            name = names[symbol] ?: symbol,
            side = side,
            description = side.label,
            quantity = quantity,
            price = price,
            amount = price * quantity,
            cost = order.number("paid_fee"),
            currency = quote,
        )
    }

    private companion object {
        val QUOTES = listOf("KRW", "BTC", "USDT")
        const val PAGE_SIZE = 1_000
        /** 주문마다 한 번씩 더 조회하므로 기다리는 시간을 제한한다. */
        const val MAX_ORDERS = 300
    }
}
