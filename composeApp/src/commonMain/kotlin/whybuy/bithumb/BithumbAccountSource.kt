package whybuy.bithumb

import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.plus
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import whybuy.AccountSource
import whybuy.BITHUMB_ACCOUNT
import whybuy.CryptoAccount
import whybuy.DomesticAccount
import whybuy.Holding
import whybuy.Market
import whybuy.OverseasAccount
import whybuy.Trade
import whybuy.TradePage
import whybuy.TradeSide
import whybuy.number
import whybuy.text

class BithumbAccountSource(private val client: BithumbClient) : AccountSource {
    override val markets = listOf(Market.CRYPTO)

    /** 거래되는 마켓(KRW-BTC 등)과 코인의 한글 이름. */
    private var listed: Map<String, String>? = null
    /** 끝난 주문은 바뀌지 않으므로 마지막으로 체결된 시각을 다시 묻지 않는다. */
    private val filledAt = mutableMapOf<String, String>()

    /** 빗썸은 계좌번호를 알려주지 않는다. 키로 잔고가 조회되는지만 확인한다. */
    override suspend fun accountNumber(): String {
        client.list(BithumbReadApi.BALANCES)
        return BITHUMB_ACCOUNT
    }

    override suspend fun domestic(): DomesticAccount = throw BithumbException(null, "빗썸에는 주식이 없습니다.")
    override suspend fun overseas(): OverseasAccount = throw BithumbException(null, "빗썸에는 주식이 없습니다.")

    override suspend fun crypto(): CryptoAccount {
        val (cash, coins) = client.list(BithumbReadApi.BALANCES).partition { it.text("currency") == "KRW" }
        val owned = coins.filter { it.quantity() > 0 }
        val listed = if (owned.isEmpty()) emptyMap() else loadListed()
        val prices = prices(owned.map { it.text("currency") }, listed.keys)
        fun won(symbol: String): Double? = if (symbol == "KRW") 1.0 else prices["KRW-$symbol"]
            // 원화 마켓에 없는 코인은 BTC 가격을 원화로 바꾼다.
            ?: prices["BTC-$symbol"]?.let { price -> prices["KRW-BTC"]?.let { price * it } }

        val (priced, unpriced) = owned.partition { won(it.text("currency")) != null }
        val names = listed.names()
        val holdings = priced.map { row ->
            val symbol = row.text("currency")
            val quantity = row.quantity()
            val current = won(symbol)!!
            // 산 가격을 모르는 코인은 전액을 수익으로 보지 않고 손익을 비워 둔다.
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

    /** 없는 마켓이 하나라도 섞이면 전체가 실패하므로 거래되는 마켓만 묻는다. */
    private suspend fun prices(symbols: List<String>, listed: Set<String>): Map<String, Double> =
        (symbols.flatMap { listOf("KRW-$it", "BTC-$it") } + "KRW-BTC").distinct().filter { it in listed }
            .chunked(MAX_TICKERS)
            .flatMap { client.list(BithumbReadApi.TICKERS, mapOf("markets" to it.joinToString(","))) }
            .associate { it.text("market") to it.number("trade_price") }

    private suspend fun loadListed(): Map<String, String> = client.list(BithumbReadApi.MARKETS)
        .associate { it.text("market") to it.text("korean_name") }
        .also { listed = it }

    private fun Map<String, String>.names() = entries.associate { (market, name) -> market.substringAfter('-') to name }

    override suspend fun trades(market: Market, from: LocalDate, to: LocalDate): TradePage {
        if (market != Market.CRYPTO) return TradePage(emptyList(), truncated = false)
        // 한 번에 7일씩만 조회된다.
        val weeks = generateSequence(from) { it.plus(DatePeriod(days = 7)) }.takeWhile { it <= to }.toList()
        val orders = linkedMapOf<String, JsonObject>()
        var truncated = false
        for (start in weeks.asReversed()) {
            if (orders.size > MAX_ORDERS) break
            val end = minOf(start.plus(DatePeriod(days = 7)), to.plus(DatePeriod(days = 1)))
            val page = client.single(
                BithumbReadApi.CLOSED_ORDERS,
                mapOf(
                    "start_time" to start.millis(), "end_time" to end.millis(),
                    "limit" to "$PAGE_SIZE", "order_by" to "desc",
                ),
            )
            if (page.text("has_next") == "true") truncated = true
            val rows = page["data"] as? JsonArray ?: throw BithumbException(null, "빗썸 서버의 응답을 읽지 못했습니다.")
            // 일부만 체결된 뒤 취소된 주문도 체결된 만큼은 거래다.
            rows.filterIsInstance<JsonObject>().filter { it.number("executed_volume") > 0 }
                .forEach { orders.getOrPut(it.text("order_id")) { it } }
        }
        if (orders.size > MAX_ORDERS) truncated = true
        val names = if (orders.isEmpty()) emptyMap() else (listed ?: loadListed()).names()
        val trades = orders.values.take(MAX_ORDERS).mapNotNull { order ->
            trade(order, names).also { if (it == null) truncated = true }
        }
        return TradePage(trades.sortedByDescending { it.first }.map { it.second }, truncated)
    }

    private fun LocalDate.millis() = atStartOfDayIn(SEOUL).toEpochMilliseconds().toString()

    /** 주문 목록에는 주문한 시각만 있어 주문마다 체결 시각을 읽는다. */
    private suspend fun filledAt(order: JsonObject): String {
        val id = order.text("order_id")
        filledAt[id]?.let { return it }
        val fills = try {
            client.single(BithumbReadApi.ORDER, mapOf("uuid" to id))["trades"] as? JsonArray
        } catch (e: BithumbException) {
            // 주문 하나를 찾지 못해도 나머지 거래는 보여준다.
            if (e.code != "order_not_found") throw e
            null
        }
        val time = fills.orEmpty().filterIsInstance<JsonObject>().maxOfOrNull { it.text("created_at") }
        return (time?.ifBlank { null } ?: order.text("created_at")).also { filledAt[id] = it }
    }

    /** 체결 시각과 거래. 체결가를 알 수 없으면 null이다. */
    private suspend fun trade(order: JsonObject, names: Map<String, String>): Pair<String, Trade>? {
        val (quote, symbol) = order.text("market").split('-', limit = 2).takeIf { it.size == 2 } ?: return null
        val quantity = order.number("executed_volume")
        val amount = order.number("executed_funds")
        if (amount <= 0) return null
        val time = filledAt(order)
        val side = when (order.text("side")) {
            "bid" -> TradeSide.BUY
            "ask" -> TradeSide.SELL
            else -> TradeSide.OTHER
        }
        return time to Trade(
            market = Market.CRYPTO,
            date = time.take(10).replace("-", ""),
            number = order.text("order_id"),
            symbol = symbol,
            name = names[symbol] ?: symbol,
            side = side,
            description = side.label,
            quantity = quantity,
            price = amount / quantity,
            amount = amount,
            cost = order.number("paid_fee"),
            currency = quote,
        )
    }

    private companion object {
        val SEOUL = TimeZone.of("Asia/Seoul")
        const val MAX_TICKERS = 200
        const val PAGE_SIZE = 1_000
        /** 주문마다 한 번씩 더 조회하므로 기다리는 시간을 제한한다. */
        const val MAX_ORDERS = 300
    }
}
