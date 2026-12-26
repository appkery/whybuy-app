package whybuy.db

import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import whybuy.AccountSource
import whybuy.DomesticAccount
import whybuy.ForeignCash
import whybuy.Holding
import whybuy.Market
import whybuy.OverseasAccount
import whybuy.Trade
import whybuy.TradePage
import whybuy.broker.compact
import whybuy.broker.koreanSymbol
import whybuy.broker.percent
import whybuy.broker.sideOf
import whybuy.broker.withUniqueNumbers
import whybuy.number
import whybuy.text

class DbAccountSource(private val client: DbClient) : AccountSource {
    /** 거래가 없는 계좌는 번호를 알려주는 API가 없다. 키로 조회되는지만 확인하고 사용자가 적은 번호를 쓴다. */
    override suspend fun accountNumber(): String {
        client.fetch(DbReadApi.DEPOSIT)
        return client.credentials.account
    }

    override suspend fun domestic(): DomesticAccount {
        val holdings = client.fetch(DbReadApi.BALANCE, mapOf("QryTpCode0" to JsonPrimitive("0"))).complete()
            .rows("Out1").filter { it.number("BalQty0") != 0.0 }
        val cash = client.fetch(DbReadApi.DEPOSIT).rows("Out1").firstOrNull()
        return DomesticAccount(
            deposit = cash?.number("DpsBalAmt"),
            depositD2 = cash?.number("PrsmptDpsD2"),
            // 종목을 정하지 않은 주문 가능 금액은 알려주지 않는다.
            orderable = null,
            invested = holdings.sumOf { it.number("PchsAmt") },
            value = holdings.sumOf { it.number("EvalAmt") },
            profit = holdings.sumOf { it.number("EvalPnlAmt") },
            holdings = holdings.mapIndexed { index, row ->
                val quantity = row.number("BalQty0")
                Holding(
                    market = Market.KR,
                    symbol = koreanSymbol(row.text("IsuNo")),
                    name = row.text("IsuNm"),
                    quantity = quantity,
                    averagePrice = row.number("PchsAmt") / quantity,
                    currentPrice = row.number("NowPrc"),
                    value = row.number("EvalAmt"),
                    profit = row.number("EvalPnlAmt"),
                    // 수익률의 단위가 명세에 없어 금액으로 계산한다.
                    profitRate = percent(row.number("EvalPnlAmt"), row.number("PchsAmt")),
                    valueKrw = row.number("EvalAmt"),
                    lot = "$index",
                )
            },
        )
    }

    private suspend fun overseasBalance(kind: String) = client.fetch(
        DbReadApi.US_BALANCE,
        mapOf(
            "TrxTpCode" to JsonPrimitive(kind), "CmsnTpCode" to JsonPrimitive("0"),
            "WonFcurrTpCode" to JsonPrimitive("2"), "DpntBalTpCode" to JsonPrimitive("0"),
        ),
    ).complete()

    override suspend fun overseas(): OverseasAccount {
        val cash = overseasBalance("1").rows("Out1")
        val rows = overseasBalance("2").rows("Out2")
            .filter { it.text("CrcyCode") == Market.US.currency && it.number("AstkExecBaseQty") != 0.0 }
        return OverseasAccount(
            cash = cash.distinctBy { it.text("CrcyCode") }
                .map { ForeignCash(it.text("CrcyCode"), it.number("FcurrDps")) }
                .filter { it.amount != 0.0 && it.currency !in setOf("", "KRW") },
            investedKrw = rows.sumOf { it.number("WonAmt3") },
            valueUsd = rows.sumOf { it.number("AstkEvalAmt") },
            valueKrw = rows.sumOf { it.number("WonAmt4") },
            profitKrw = rows.sumOf { it.number("WonAmt5") },
            holdings = rows.mapIndexed { index, row ->
                Holding(
                    market = Market.US,
                    symbol = row.text("AstkIsuNo"),
                    name = row.text("AstkHanglIsuNm"),
                    quantity = row.number("AstkExecBaseQty"),
                    averagePrice = row.number("AstkAvrPchsPrc"),
                    currentPrice = row.number("AstkNowPrc"),
                    value = row.number("AstkEvalAmt"),
                    profit = row.number("AstkEvalPnlAmt"),
                    profitRate = percent(row.number("AstkEvalPnlAmt"), row.number("AstkBuyAmt")),
                    valueKrw = row.number("WonAmt4"),
                    lot = "$index",
                )
            },
        )
    }

    override suspend fun trades(market: Market, from: LocalDate, to: LocalDate): TradePage = when (market) {
        Market.KR -> domesticTrades(from, to)
        Market.US -> overseasTrades(from, to)
        Market.CRYPTO, Market.PENSION -> TradePage(emptyList(), truncated = false)
    }

    /** 한 번에 12개월까지만 조회할 수 있어 6개월씩 나눈다. */
    private suspend fun domesticTrades(from: LocalDate, to: LocalDate): TradePage {
        val pages = buildList {
            var start = from
            while (start <= to) {
                val end = minOf(to, start.plus(DatePeriod(months = 6)).minus(DatePeriod(days = 1)))
                add(
                    client.fetch(
                        DbReadApi.TRADES,
                        mapOf(
                            "QryTp" to JsonPrimitive("3"), "QrySrtDt" to JsonPrimitive(start.compact()),
                            "QryEndDt" to JsonPrimitive(end.compact()), "SrtNo" to JsonPrimitive(0),
                            "IsuNo" to JsonPrimitive(""),
                        ),
                    ),
                )
                start = end.plus(DatePeriod(days = 1))
            }
        }
        val trades = pages.flatMap { it.rows("Out1") }.mapNotNull(::domesticTrade)
        return TradePage(trades.withUniqueNumbers().sortedByDescending { it.date }, pages.any { it.truncated })
    }

    private fun domesticTrade(row: JsonObject): Trade? {
        val side = sideOf(row.text("TpCodeNm"), row.text("SmryNm")) ?: return null
        val quantity = row.number("TrdQty")
        val cancelled = row.text("CancTpNm").let { it == "1" || "취소" in it }
        val foreign = row.text("CrcyCode").let { it.isNotEmpty() && it != "KRW" }
        if (quantity == 0.0 || cancelled || foreign) return null
        return Trade(
            market = Market.KR,
            date = row.text("TrdDt"),
            number = row.text("TrdNo"),
            symbol = koreanSymbol(row.text("IsuNo")),
            name = row.text("IsuNm"),
            side = side,
            description = row.text("SmryNm").ifBlank { row.text("TpCodeNm") },
            quantity = quantity,
            price = row.number("TrdUprc"),
            amount = row.number("TrdAmt"),
            cost = row.number("CmsnAmt") + maxOf(row.number("TaxSumAmt"), row.number("Trtax")),
        )
    }

    private suspend fun overseasTrades(from: LocalDate, to: LocalDate): TradePage {
        val pages = client.fetch(
            DbReadApi.US_TRADES,
            mapOf(
                "QrySrtDt" to JsonPrimitive(from.compact()), "QryEndDt" to JsonPrimitive(to.compact()),
                "AstkIsuNo" to JsonPrimitive(""), "AstkBnsTpCode" to JsonPrimitive("0"),
                "StnlnTpCode" to JsonPrimitive("1"), "QryTpCode" to JsonPrimitive("1"),
                "WonFcurrTpCode" to JsonPrimitive("2"), "BaseDdTpCode" to JsonPrimitive("1"),
                "DpntBalTpCode" to JsonPrimitive("0"),
            ),
        )
        val trades = pages.rows("Out")
            .filter { it.number("AstkExecQty") != 0.0 && it.text("CrcyCode") == Market.US.currency }
            .mapNotNull { row ->
                Trade(
                    market = Market.US,
                    date = row.text("OrdDt"),
                    number = row.text("OrdNo"),
                    symbol = row.text("AstkIsuNo"),
                    name = row.text("AstkHanglIsuNm"),
                    side = sideOf(row.text("BnsTpNm")) ?: return@mapNotNull null,
                    description = row.text("BnsTpNm"),
                    quantity = row.number("AstkExecQty"),
                    price = row.number("AstkExecPrc"),
                    amount = row.number("AstkExecAmt"),
                    cost = row.number("AstkExecCmsn") + row.number("AstkExecLclCmsn"),
                )
            }
        return TradePage(trades.withUniqueNumbers().sortedByDescending { it.date }, pages.truncated)
    }
}
