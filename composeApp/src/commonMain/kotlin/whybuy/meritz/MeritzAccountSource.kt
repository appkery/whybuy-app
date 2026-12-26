package whybuy.meritz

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
import whybuy.broker.compact
import whybuy.broker.koreanSymbol
import whybuy.broker.sideOf
import whybuy.broker.withUniqueNumbers
import whybuy.number
import whybuy.text

class MeritzAccountSource(private val client: MeritzClient) : AccountSource {
    /** 계좌번호를 알려주는 API가 없다. 키로 조회되는지만 확인하고 사용자가 적은 번호를 쓴다. */
    override suspend fun accountNumber(): String {
        client.fetch(MeritzReadApi.DEPOSIT)
        return client.credentials.account
    }

    override suspend fun domestic(): DomesticAccount {
        // 해외 주식도 같은 목록에 섞여 온다.
        val rows = client.fetch(MeritzReadApi.HOLDINGS).complete().rows("data")
            .filter { it.text("pros_trgt_cls_code") == "1" && it.number("rmnd_qty") != 0.0 }
        val cash = client.fetch(MeritzReadApi.DEPOSIT).rows("data").firstOrNull()
        return DomesticAccount(
            deposit = cash?.number("tfam"),
            depositD2 = cash?.number("d2_aft_tfam"),
            orderable = cash?.number("oder_able_cash_amt"),
            invested = rows.sumOf { it.number("byng_amt") },
            value = rows.sumOf { it.number("vltn_amt") },
            profit = rows.sumOf { it.number("vltn_prls_amt") },
            holdings = rows.mapIndexed { index, row ->
                Holding(
                    market = Market.KR,
                    symbol = koreanSymbol(row.text("iscd")),
                    name = row.text("isnm"),
                    quantity = row.number("rmnd_qty"),
                    averagePrice = row.number("byng_unpr"),
                    currentPrice = row.number("psnt_prc"),
                    value = row.number("vltn_amt"),
                    profit = row.number("vltn_prls_amt"),
                    profitRate = row.number("ert"),
                    valueKrw = row.number("vltn_amt"),
                    lot = "$index",
                )
            },
        )
    }

    override suspend fun overseas(): OverseasAccount {
        val rows = client.fetch(MeritzReadApi.US_HOLDINGS).complete().rows("data")
            .filter { it.text("crcd") == Market.US.currency && it.number("rmnd_dqty") != 0.0 }
        val cash = client.fetch(MeritzReadApi.US_CASH).rows("data")
        fun krw(field: String) = rows.sumOf { it.number(field) * it.number("exrt") }
        return OverseasAccount(
            cash = cash.distinctBy { it.text("crcd") }.map { ForeignCash(it.text("crcd"), it.number("frcr_amt")) }
                .filter { it.amount != 0.0 && it.currency !in setOf("", "KRW") },
            investedKrw = krw("byov_camt"),
            valueUsd = rows.sumOf { it.number("frcr_vltn_amt") },
            valueKrw = krw("frcr_vltn_amt"),
            profitKrw = krw("vltn_prls_camt"),
            holdings = rows.mapIndexed { index, row ->
                Holding(
                    market = Market.US,
                    symbol = row.text("ovrs_stck_symb_iscd").ifBlank { ticker(row) },
                    name = row.text("isnm"),
                    quantity = row.number("rmnd_dqty"),
                    averagePrice = row.number("avrg_unpr"),
                    currentPrice = row.number("psnt_prc"),
                    value = row.number("frcr_vltn_amt"),
                    profit = row.number("vltn_prls_camt"),
                    profitRate = row.number("vltn_ert"),
                    valueKrw = row.number("frcr_vltn_amt") * row.number("exrt"),
                    lot = "$index",
                )
            },
        )
    }

    /** "AAPL.OQ"처럼 뒤에 붙은 거래소를 뗀다. */
    private fun ticker(row: JsonObject) = row.text("iscd").substringBeforeLast('.')

    override suspend fun trades(market: Market, from: LocalDate, to: LocalDate): TradePage = when (market) {
        Market.KR -> domesticTrades(from, to)
        Market.US -> overseasTrades(from, to)
        Market.CRYPTO, Market.PENSION -> TradePage(emptyList(), truncated = false)
    }

    /** 국내 주문 내역은 하루씩만 조회할 수 있어, 기간으로 조회되는 계좌 거래 내역을 쓴다. */
    private suspend fun domesticTrades(from: LocalDate, to: LocalDate): TradePage {
        val pages = client.fetch(
            MeritzReadApi.TRANSACTIONS,
            // 순번을 붙이는 순서가 바뀌지 않게 항상 오래된 거래부터 받는다.
            mapOf("from" to from.compact(), "to" to to.compact(), "sort" to "ASC"),
            // 한 쪽에 10건뿐이다.
            maxPages = 60,
        )
        return TradePage(
            pages.rows("data").mapNotNull(::domesticTrade).withUniqueNumbers().sortedByDescending { it.date },
            pages.truncated,
        )
    }

    private fun domesticTrade(row: JsonObject): Trade? {
        val code = row.text("iscd")
        // 해외 주식은 종목 코드 뒤에 거래소가 붙는다.
        if ('.' in code || row.text("cncl_yn") == "Y") return null
        val side = sideOf(row.text("smcd_name")) ?: return null
        val quantity = row.number("if_tr_qty").takeIf { it != 0.0 } ?: row.number("tr_qty")
        if (quantity == 0.0) return null
        val price = row.number("byng_unpr")
        return Trade(
            market = Market.KR,
            date = row.text("tr_date"),
            number = row.text("tran_srno"),
            symbol = koreanSymbol(code),
            name = row.text("kor_isnm"),
            side = side,
            description = row.text("smcd_name"),
            quantity = quantity,
            price = price,
            amount = row.number("tr_amt").takeIf { it != 0.0 } ?: (quantity * price),
            cost = listOf("deal_fee", "fee", "trtx", "srtx", "intx", "rstx").sumOf { row.number(it) },
        )
    }

    private suspend fun overseasTrades(from: LocalDate, to: LocalDate): TradePage {
        val pages = client.fetch(
            MeritzReadApi.US_TRADES,
            mapOf(
                "oder_sta_date" to from.compact(), "oder_fin_date" to to.compact(),
                "seln_byov_clcd" to "0", "cntg_cls_code" to "1",
            ),
        )
        val trades = pages.rows("data")
            .filter { it.number("cntg_dqty") != 0.0 && it.text("crcd") == Market.US.currency }
            .map { row ->
                val side = when (row.text("seln_byov_clcd")) {
                    "1" -> TradeSide.SELL
                    "2" -> TradeSide.BUY
                    else -> TradeSide.OTHER
                }
                Trade(
                    market = Market.US,
                    date = row.text("oder_date"),
                    number = listOf(row.text("oder_no"), row.text("cntg_no")).filter { it.isNotEmpty() }.joinToString("-"),
                    symbol = ticker(row),
                    name = row.text("kor_isnm"),
                    side = side,
                    description = side.label,
                    quantity = row.number("cntg_dqty"),
                    price = row.number("cntg_crnc_prc"),
                    amount = row.number("cntg_camt"),
                    cost = null,
                )
            }
        return TradePage(trades.withUniqueNumbers().sortedByDescending { it.date }, pages.truncated)
    }
}
