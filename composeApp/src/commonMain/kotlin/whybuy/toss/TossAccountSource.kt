package whybuy.toss

import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.JsonObject
import whybuy.AccountSource
import whybuy.DomesticAccount
import whybuy.ForeignCash
import whybuy.Holding
import whybuy.Market
import whybuy.OverseasAccount
import whybuy.Trade
import whybuy.TradePage
import whybuy.TradeSide
import whybuy.broker.BrokerException
import whybuy.broker.rows
import whybuy.number
import whybuy.text

class TossAccountSource(private val client: TossClient) : AccountSource {
    private var account: JsonObject? = null

    private suspend fun account(): JsonObject = account
        ?: (client.get(TossReadApi.ACCOUNTS).rows("result").firstOrNull()
            ?: throw BrokerException(null, "토스증권에서 조회할 수 있는 계좌를 찾지 못했습니다."))
            .also { account = it }

    override suspend fun accountNumber(): String = account().text("accountNo")
        .ifBlank { throw BrokerException(null, "토스증권에서 계좌번호를 받지 못했습니다.") }

    private suspend fun get(api: TossReadApi, query: Map<String, String> = emptyMap()) =
        client.get(api, query, account().text("accountSeq"))["result"] as? JsonObject ?: JsonObject(emptyMap())

    private suspend fun items(country: String) = get(TossReadApi.HOLDINGS).rows("items")
        .filter { it.text("marketCountry") == country && it.number("quantity") != 0.0 }

    /** 예수금은 알려주지 않고, 미수를 빼고 살 수 있는 금액만 알려준다. */
    private suspend fun buyingPower(currency: String) =
        get(TossReadApi.BUYING_POWER, mapOf("currency" to currency)).number("cashBuyingPower")

    private fun JsonObject.inner(name: String) = this[name] as? JsonObject ?: JsonObject(emptyMap())
    private val JsonObject.invested get() = inner("marketValue").number("purchaseAmount")
    private val JsonObject.value get() = inner("marketValue").number("amount")
    private val JsonObject.profit get() = inner("profitLoss").number("amount")

    private fun holding(row: JsonObject, market: Market, exchangeRate: Double, index: Int) = Holding(
        market = market,
        symbol = row.text("symbol"),
        name = row.text("name"),
        quantity = row.number("quantity"),
        averagePrice = row.number("averagePurchasePrice"),
        currentPrice = row.number("lastPrice"),
        value = row.value,
        profit = row.profit,
        profitRate = row.inner("profitLoss").number("rate") * 100,
        valueKrw = row.value * exchangeRate,
        lot = "$index",
    )

    override suspend fun domestic(): DomesticAccount {
        val rows = items("KR")
        return DomesticAccount(
            deposit = null,
            depositD2 = null,
            orderable = buyingPower("KRW"),
            invested = rows.sumOf { it.invested },
            value = rows.sumOf { it.value },
            profit = rows.sumOf { it.profit },
            holdings = rows.mapIndexed { index, row -> holding(row, Market.KR, 1.0, index) },
        )
    }

    override suspend fun overseas(): OverseasAccount {
        val rows = items("US")
        val rate = if (rows.isEmpty()) 0.0 else exchangeRate()
        return OverseasAccount(
            cash = listOf(ForeignCash("USD", buyingPower("USD"))).filter { it.amount != 0.0 },
            investedKrw = rows.sumOf { it.invested } * rate,
            valueUsd = rows.sumOf { it.value },
            valueKrw = rows.sumOf { it.value } * rate,
            profitKrw = rows.sumOf { it.profit } * rate,
            holdings = rows.mapIndexed { index, row -> holding(row, Market.US, rate, index) },
        )
    }

    private suspend fun exchangeRate(): Double {
        val result = client.get(TossReadApi.EXCHANGE_RATE, mapOf("baseCurrency" to "USD", "quoteCurrency" to "KRW"))
            .rows("result").firstOrNull()
        return result?.let { it.number("midRate").takeIf { rate -> rate > 0 } ?: it.number("rate") }?.takeIf { it > 0 }
            ?: throw BrokerException(null, "토스증권에서 환율을 받지 못했습니다.")
    }

    override suspend fun trades(market: Market, from: LocalDate, to: LocalDate): TradePage {
        if (market != Market.KR && market != Market.US) return TradePage(emptyList(), truncated = false)
        val orders = mutableListOf<JsonObject>()
        var cursor: String? = null
        var truncated = false
        for (page in 1..MAX_PAGES) {
            val result = get(
                TossReadApi.ORDER_LIST,
                mapOf("status" to "CLOSED", "from" to "$from", "to" to "$to", "limit" to "100") +
                    listOfNotNull(cursor?.let { "cursor" to it }),
            )
            orders += result.rows("orders")
            val next = result.text("nextCursor")
            if (result.text("hasNext") != "true" || next.isEmpty()) break
            if (page == MAX_PAGES || next == cursor) {
                truncated = true
                break
            }
            cursor = next
        }
        // 취소한 주문도 일부 체결됐을 수 있어 상태 대신 체결 수량을 본다.
        val filled = orders.filter {
            it.text("currency") == market.currency && it.inner("execution").number("filledQuantity") != 0.0
        }
        val names = names(filled.map { it.text("symbol") }.distinct())
        return TradePage(filled.map { trade(it, market, names) }.sortedByDescending { it.date }, truncated)
    }

    /** 주문 목록에는 종목 이름이 없다. */
    private suspend fun names(symbols: List<String>): Map<String, String> = symbols.chunked(200).flatMap { chunk ->
        client.get(TossReadApi.STOCKS, mapOf("symbols" to chunk.joinToString(","))).rows("result")
    }.associate { it.text("symbol") to it.text("name") }

    private fun trade(row: JsonObject, market: Market, names: Map<String, String>): Trade {
        val execution = row.inner("execution")
        val side = when (row.text("side")) {
            "BUY" -> TradeSide.BUY
            "SELL" -> TradeSide.SELL
            else -> TradeSide.OTHER
        }
        return Trade(
            market = market,
            date = row.text("orderedAt").take(10).replace("-", ""),
            number = row.text("orderId"),
            symbol = row.text("symbol"),
            name = names[row.text("symbol")].orEmpty().ifBlank { row.text("symbol") },
            side = side,
            description = side.label,
            quantity = execution.number("filledQuantity"),
            price = execution.number("averageFilledPrice"),
            amount = execution.number("filledAmount"),
            cost = if (execution.text("commission").isEmpty() && execution.text("tax").isEmpty()) null
            else execution.number("commission") + execution.number("tax"),
        )
    }

    private companion object {
        const val MAX_PAGES = 20
    }
}
