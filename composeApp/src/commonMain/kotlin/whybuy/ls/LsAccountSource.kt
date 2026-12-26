package whybuy.ls

import kotlinx.datetime.LocalDate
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
import whybuy.broker.BrokerException
import whybuy.broker.compact
import whybuy.broker.isDate
import whybuy.broker.koreanSymbol
import whybuy.broker.koreanToday
import whybuy.broker.sideOf
import whybuy.broker.withUniqueNumbers
import whybuy.number
import whybuy.text

class LsAccountSource(
    private val client: LsClient,
    private val today: () -> LocalDate = ::koreanToday,
) : AccountSource {

    override suspend fun accountNumber(): String =
        deposit().rows("CSPAQ12200OutBlock1").firstOrNull()?.text("AcntNo").orEmpty()
            .ifBlank { throw BrokerException(null, "LS증권에서 계좌번호를 받지 못했습니다.") }

    private suspend fun deposit() = client.fetch(LsReadApi.DEPOSIT, mapOf("BalCreTp" to JsonPrimitive("0")), maxPages = 1)

    override suspend fun domestic(): DomesticAccount {
        val holdings = client.fetch(
            LsReadApi.BALANCE,
            mapOf(
                // 평균 단가, 체결 기준, 정규장 가격, 비용 미포함
                "prcgb" to JsonPrimitive("1"), "chegb" to JsonPrimitive("2"), "dangb" to JsonPrimitive("0"),
                "charge" to JsonPrimitive("0"), "cts_expcode" to JsonPrimitive(""),
            ),
        ).complete().rows("t0424OutBlock1").filter { it.number("janqty") != 0.0 }
        val cash = deposit().rows("CSPAQ12200OutBlock2").firstOrNull()
        return DomesticAccount(
            deposit = cash?.number("Dps"),
            depositD2 = cash?.number("D2Dps"),
            orderable = cash?.number("MnyOrdAbleAmt"),
            invested = holdings.sumOf { it.number("mamt") },
            value = holdings.sumOf { it.number("appamt") },
            profit = holdings.sumOf { it.number("dtsunik") },
            holdings = holdings.mapIndexed { index, row ->
                Holding(
                    market = Market.KR,
                    symbol = koreanSymbol(row.text("expcode")),
                    name = row.text("hname"),
                    quantity = row.number("janqty"),
                    averagePrice = row.number("pamt"),
                    currentPrice = row.number("price"),
                    value = row.number("appamt"),
                    profit = row.number("dtsunik"),
                    profitRate = row.number("sunikrt"),
                    valueKrw = row.number("appamt"),
                    lot = "$index",
                )
            },
        )
    }

    override suspend fun overseas(): OverseasAccount {
        val balance = client.fetch(
            LsReadApi.US_BALANCE,
            mapOf(
                "RecCnt" to JsonPrimitive(1), "BaseDt" to JsonPrimitive(today().compact()),
                "CrcyCode" to JsonPrimitive("USD"), "AstkBalTpCode" to JsonPrimitive("00"),
            ),
        ).complete()
        val rows = balance.rows("COSOQ00201OutBlock4")
            .filter { it.text("CrcyCode") == Market.US.currency && it.number("AstkBalQty") != 0.0 }
        val valueKrw = rows.sumOf { it.number("StkConvEvalAmt") }
        val profitKrw = rows.sumOf { it.number("ConvEvalPnlAmt") }
        return OverseasAccount(
            cash = balance.rows("COSOQ00201OutBlock3").distinctBy { it.text("CrcyCode") }
                .map { ForeignCash(it.text("CrcyCode"), it.number("FcurrDps")) }
                .filter { it.amount != 0.0 && it.currency !in setOf("", "KRW") },
            investedKrw = valueKrw - profitKrw,
            valueUsd = rows.sumOf { it.number("FcurrEvalAmt") },
            valueKrw = valueKrw,
            profitKrw = profitKrw,
            holdings = rows.mapIndexed { index, row ->
                Holding(
                    market = Market.US,
                    symbol = row.text("ShtnIsuNo").ifBlank { row.text("IsuNo") },
                    name = row.text("JpnMktHanglIsuNm"),
                    quantity = row.number("AstkBalQty"),
                    averagePrice = row.number("FcstckUprc"),
                    currentPrice = row.number("OvrsScrtsCurpri"),
                    value = row.number("FcurrEvalAmt"),
                    profit = row.number("FcurrEvalPnlAmt"),
                    profitRate = row.number("PnlRat"),
                    valueKrw = row.number("StkConvEvalAmt"),
                    lot = "$index",
                )
            },
        )
    }

    override suspend fun trades(market: Market, from: LocalDate, to: LocalDate): TradePage {
        val stockClass = when (market) {
            Market.KR -> "01"
            Market.US -> "05"
            Market.CRYPTO, Market.PENSION -> return TradePage(emptyList(), truncated = false)
        }
        val pages = client.fetch(
            LsReadApi.TRADES,
            mapOf(
                "RecCnt" to JsonPrimitive(1), "QryTp" to JsonPrimitive("3"),
                "QrySrtDt" to JsonPrimitive(from.compact()), "QryEndDt" to JsonPrimitive(to.compact()),
                "SrtNo" to JsonPrimitive(0), "PdptnCode" to JsonPrimitive("01"),
                "IsuLgclssCode" to JsonPrimitive(stockClass), "IsuNo" to JsonPrimitive(""),
            ),
        )
        val trades = pages.rows("CDPCQ04700OutBlock3").mapNotNull { trade(it, market) }
        return TradePage(trades.withUniqueNumbers().sortedByDescending { it.date }, pages.truncated)
    }

    private fun trade(row: JsonObject, market: Market): Trade? {
        val side = sideOf(row.text("TpCodeNm"), row.text("SmryNm")) ?: return null
        val quantity = row.number("TrdQty")
        val cancelled = row.text("CancTpNm").let { it == "1" || "취소" in it }
        if (quantity == 0.0 || cancelled) return null
        val us = market == Market.US
        if (us && row.text("CrcyCode") != Market.US.currency) return null
        val price = row.number("TrdUprc")
        return Trade(
            market = market,
            // 원장의 거래일은 결제일일 수 있어 주문한 날이 있으면 그날을 쓴다.
            date = row.text("OrdDt").takeIf(::isDate) ?: row.text("TrdDt"),
            number = row.text("TrdNo"),
            symbol = koreanSymbol(row.text("IsuNo")).takeIf { !us } ?: row.text("IsuNo"),
            name = row.text("IsuNm"),
            side = side,
            description = row.text("SmryNm").ifBlank { row.text("TpCodeNm") },
            quantity = quantity,
            price = price,
            amount = row.number(if (us) "FcurrTrdAmt" else "TrdAmt").takeIf { it != 0.0 } ?: (quantity * price),
            cost = if (us) row.number("FcurrCmsnAmt") + row.number("FcurrTaxSumAmt")
            else row.number("CmsnAmt") + maxOf(row.number("TaxSumAmt"), row.number("Trtax")),
        )
    }
}
