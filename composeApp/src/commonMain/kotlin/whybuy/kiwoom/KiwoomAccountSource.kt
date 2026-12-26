package whybuy.kiwoom

import kotlin.math.abs
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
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
import whybuy.guessMarket
import whybuy.number
import whybuy.text

class KiwoomAccountSource(private val client: KiwoomClient) : AccountSource {

    override suspend fun accountNumber(): String =
        client.fetch(ReadApi.ACCOUNT_NUMBER, maxPages = 1).first.text("acctNo")

    override suspend fun domestic(): DomesticAccount {
        val deposit = client.fetch(ReadApi.DOMESTIC_DEPOSIT, mapOf("qry_tp" to "3"), maxPages = 1).first
        val balance = client.fetch(ReadApi.DOMESTIC_BALANCE, mapOf("qry_tp" to "1", "dmst_stex_tp" to "KRX"))
        val summary = balance.first
        return DomesticAccount(
            deposit = deposit.number("entr"),
            depositD2 = deposit.number("d2_entra"),
            orderable = deposit.number("ord_alow_amt"),
            invested = summary.number("tot_pur_amt"),
            value = summary.number("tot_evlt_amt"),
            profit = summary.number("tot_evlt_pl"),
            holdings = balance.rows("acnt_evlt_remn_indv_tot").mapIndexed { index, row ->
                Holding(
                    market = Market.KR,
                    symbol = domesticSymbol(row.text("stk_cd")),
                    name = row.text("stk_nm"),
                    quantity = row.number("rmnd_qty"),
                    averagePrice = row.number("pur_pric"),
                    currentPrice = abs(row.number("cur_prc")),
                    value = row.number("evlt_amt"),
                    profit = row.number("evltv_prft"),
                    profitRate = row.number("prft_rt"),
                    valueKrw = row.number("evlt_amt"),
                    lot = "$index",
                    group = guessMarket(row.text("stk_nm")),
                )
            },
        )
    }

    override suspend fun overseas(): OverseasAccount {
        val balance = fetchUs(ReadApi.US_BALANCE, mapOf("stex_tp" to "", "stk_cd" to ""))
        val deposit = fetchUs(ReadApi.US_DEPOSIT, mapOf("cmsn_incl_tp" to "", "exrt_tp" to ""))
        val summary = balance.first
        return OverseasAccount(
            cash = deposit.rows("result_list")
                .map { ForeignCash(it.text("crnc_code"), it.number("fx_entr")) }
                .filter { it.amount != 0.0 },
            investedKrw = summary.number("tot_prch_amt_krw"),
            valueUsd = summary.number("tot_evlt_amt"),
            valueKrw = summary.number("tot_evlt_amt_krw"),
            profitKrw = summary.number("tot_pl_amt_krw"),
            holdings = balance.rows("result_list").mapIndexed { index, row ->
                Holding(
                    market = Market.US,
                    symbol = row.text("stk_cd"),
                    name = row.text("frgn_stk_nm"),
                    quantity = row.number("poss_qty"),
                    averagePrice = row.number("frgn_stk_book_uv"),
                    currentPrice = row.number("now_pric"),
                    value = row.number("evlt_amt"),
                    profit = row.number("pl_amt"),
                    profitRate = row.number("pl_rt"),
                    valueKrw = row.number("evlt_amt_krw"),
                    lot = "$index",
                )
            },
        )
    }

    override suspend fun trades(market: Market, from: LocalDate, to: LocalDate): TradePage {
        // 시작일과 종료일을 모두 세어 1년을 넘으면 거절하므로, 작년 같은 날은 빼고 365일만 조회한다.
        val start = maxOf(from, to.minus(DatePeriod(days = 364)))
        val range = mapOf("strt_dt" to start.compact(), "end_dt" to to.compact(), "tp" to "3")
        val pages = when (market) {
            Market.KR -> client.fetch(
                ReadApi.DOMESTIC_TRANSACTIONS,
                range + mapOf(
                    "stk_cd" to "", "crnc_cd" to "", "gds_tp" to "1",
                    "frgn_stex_code" to "", "dmst_stex_tp" to "%", "qry_sort_tp" to "1",
                ),
            )
            Market.US -> fetchUs(
                ReadApi.US_TRANSACTIONS,
                // 명세에는 krw_repl_skip_yn이 선택값이지만 비워 보내면 1511 오류가 난다. N은 제외하지 않음.
                range + mapOf("stex_tp" to "", "stk_cd" to "", "krw_repl_skip_yn" to "N"),
            )
            Market.CRYPTO -> return TradePage(emptyList(), truncated = false)
        }
        val trades = when (market) {
            Market.KR -> pages.rows("trst_ovrl_trde_prps_array").map(::domesticTrade)
            Market.US -> pages.rows("result_list").map(::overseasTrade)
            Market.CRYPTO -> emptyList()
        }
        return TradePage(trades, pages.truncated)
    }

    /** 508540은 사용자가 볼 필요가 없다고 한 오류다. 미국 주식이 없는 계좌처럼 빈 결과로 바꾼다. */
    private suspend fun fetchUs(api: ReadApi, body: Map<String, String>): Pages = try {
        client.fetch(api, body)
    } catch (e: KiwoomException) {
        if (e.code != US_IGNORED && "$US_IGNORED" !in e.message.orEmpty()) throw e
        Pages(listOf(JsonObject(emptyMap())), truncated = false)
    }

    private fun domesticTrade(row: JsonObject) = Trade(
        market = Market.KR,
        // 거래일자(trde_dt)는 결제일이라, 실제로 사고판 날인 체결일을 우선한다.
        date = row.text("cntr_dt").ifBlank { row.text("trde_dt") },
        number = "${row.text("trde_dt")}-${row.text("trde_no")}",
        symbol = domesticSymbol(row.text("stk_cd")),
        name = row.text("stk_nm"),
        side = side(row.text("io_tp_nm"), row.text("rmrk_nm")),
        description = row.text("rmrk_nm"),
        quantity = row.number("trde_qty_jwa_cnt"),
        price = row.number("trde_unit"),
        amount = row.number("trde_amt"),
        cost = row.number("cmsn") + row.number("trde_agri_tax"),
        group = guessMarket(row.text("stk_nm")),
    )

    private fun overseasTrade(row: JsonObject) = Trade(
        market = Market.US,
        date = row.text("deal_dt"),
        number = row.text("deal_no"),
        symbol = row.text("stk_cd"),
        name = row.text("stk_nm"),
        side = side(row.text("rmrk_nm")),
        description = row.text("rmrk_nm"),
        quantity = row.number("deal_qty"),
        price = row.number("uv_exrt"),
        amount = row.number("fc_deal_amt"),
        cost = row.number("fc_cmsn") + row.number("fc_deal_tax"),
    )

    private fun side(vararg labels: String) = when {
        labels.any { "매수" in it } -> TradeSide.BUY
        labels.any { "매도" in it } -> TradeSide.SELL
        else -> TradeSide.OTHER
    }

    /** "A005930"처럼 상품 접두어(A 주식, J ELW, Q ETN)가 붙은 코드에서 6자리 종목코드만 남긴다. */
    private fun domesticSymbol(raw: String) =
        if (raw.length == 7 && raw.first() in "AJQ") raw.drop(1) else raw

    private fun LocalDate.compact() = toString().replace("-", "")

    private companion object { const val US_IGNORED = 508540 }
}
