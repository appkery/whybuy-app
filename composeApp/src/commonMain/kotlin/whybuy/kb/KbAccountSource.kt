package whybuy.kb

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
import whybuy.broker.compact
import whybuy.broker.koreanSymbol
import whybuy.broker.sideOf
import whybuy.broker.withUniqueNumbers
import whybuy.number
import whybuy.text

class KbAccountSource(private val client: KbClient) : AccountSource {
    /** 계좌번호를 알려주는 API가 없다. 키로 조회되는지만 확인하고 사용자가 적은 번호를 쓴다. */
    override suspend fun accountNumber(): String {
        client.fetch(KbReadApi.DEPOSIT)
        return client.credentials.account
    }

    /** 소수점 수량은 이름 끝에 _p6이 붙은 필드에 따로 온다. */
    private fun JsonObject.quantity(name: String) = number(name).takeIf { it != 0.0 } ?: number("${name}_p6")

    /** 보유 수량은 결제가 끝난 것만 세므로 아직 결제되지 않은 거래를 더하고 뺀다. */
    private val JsonObject.held get() = quantity("hld_q") + quantity("nstmt_b_q") - quantity("nstmt_s_q")

    override suspend fun domestic(): DomesticAccount {
        val rows = client.fetch(KbReadApi.BALANCE, mapOf("excg_mktpr_ccd" to "A")).rows("Record1")
            .filter { it.text("crncy_cd") in setOf("", "KRW") && it.text("is_cd").isNotEmpty() && it.held > 0 }
        val cash = client.fetch(KbReadApi.DEPOSIT).bodies.first()
        return DomesticAccount(
            deposit = cash.number("tdy_tfnd_amt"),
            depositD2 = cash.number("nxt2_dy_tfnd"),
            orderable = cash.number("ordr_psbl_csh"),
            invested = rows.sumOf { it.number("byng_amt") },
            value = rows.sumOf { it.number("val_amt") },
            profit = rows.sumOf { it.number("val_pl") },
            holdings = rows.mapIndexed { index, row ->
                Holding(
                    market = Market.KR,
                    symbol = koreanSymbol(row.text("is_cd")),
                    name = row.text("is_nm"),
                    quantity = row.held,
                    averagePrice = row.number("byng_avr_prc"),
                    currentPrice = row.number("now_prc"),
                    value = row.number("val_amt"),
                    profit = row.number("val_pl"),
                    profitRate = row.number("val_yld"),
                    valueKrw = row.number("val_amt"),
                    lot = "$index",
                )
            },
        )
    }

    override suspend fun overseas(): OverseasAccount {
        val rows = client.fetch(
            KbReadApi.US_BALANCE,
            // 외화 기준, 매매기준환율, 수수료 미포함
            mapOf(
                "std_crncy_f" to "1", "exch_r_aplc_f" to "2", "fee_clsf" to "1",
                "cn_f" to "", "nxt_key" to "", "mktpr_aplc_clsf" to "",
            ),
        ).complete().rows("Record2")
            .filter { it.text("crncy_clsf_nm") == Market.US.currency && it.number("frgn_hld_q_p6") != 0.0 }
        val cash = client.fetch(KbReadApi.US_CASH).rows("Record1")
        return OverseasAccount(
            cash = cash.distinctBy { it.text("crncy_cd") }.map { ForeignCash(it.text("crncy_cd"), it.number("fcrncy_tfnd")) }
                .filter { it.amount != 0.0 && it.currency !in setOf("", "KRW") },
            investedKrw = rows.sumOf { it.number("krw_exch_byng_amt") },
            valueUsd = rows.sumOf { it.value },
            valueKrw = rows.sumOf { it.number("krw_val_amt") },
            profitKrw = rows.sumOf { it.number("krw_exch_val_pl") },
            holdings = rows.mapIndexed { index, row ->
                Holding(
                    market = Market.US,
                    symbol = row.text("is_cd"),
                    name = row.text("is_nm"),
                    quantity = row.number("frgn_hld_q_p6"),
                    averagePrice = row.number("byng_avr_prc_p4"),
                    currentPrice = row.number("now_prc_p4"),
                    value = row.value,
                    profit = row.value - row.number("byng_amt"),
                    profitRate = row.number("yld"),
                    valueKrw = row.number("krw_val_amt"),
                    lot = "$index",
                )
            },
        )
    }

    /** 달러 평가금액은 알려주지 않아 현재가로 계산한다. */
    private val JsonObject.value get() = number("now_prc_p4") * number("frgn_hld_q_p6")

    override suspend fun trades(market: Market, from: LocalDate, to: LocalDate): TradePage = when (market) {
        Market.KR -> domesticTrades(from, to)
        Market.US -> overseasTrades(from, to)
        Market.CRYPTO, Market.PENSION -> TradePage(emptyList(), truncated = false)
    }

    /** 국내 체결 내역은 하루씩만 조회할 수 있어, 기간으로 조회되는 계좌 거래 내역을 쓴다. */
    private suspend fun domesticTrades(from: LocalDate, to: LocalDate): TradePage {
        val pages = client.fetch(
            KbReadApi.TRANSACTIONS,
            mapOf("strt_dt" to from.compact(), "end_dt" to to.compact(), "is_no" to "", "nxt_key" to "", "srt_clsf" to "1"),
        )
        val trades = pages.rows("Record1").mapNotNull(::domesticTrade)
        return TradePage(trades.withUniqueNumbers().sortedByDescending { it.date }, pages.truncated)
    }

    private fun domesticTrade(row: JsonObject): Trade? {
        val side = sideOf(row.text("smry_nm")) ?: return null
        val quantity = row.number("q")
        // 외화 금액이 있으면 해외 주식 거래다.
        if (quantity == 0.0 || row.number("fcrncy_amt") != 0.0) return null
        return Trade(
            market = Market.KR,
            date = row.text("dl_dt"),
            number = row.text("dl_sq"),
            symbol = koreanSymbol(row.text("stnd_is_cd")),
            name = row.text("is_nm"),
            side = side,
            description = row.text("smry_nm"),
            quantity = quantity,
            price = row.number("dl_uprc"),
            amount = row.number("dl_amt"),
            cost = listOf("fee", "dl_tx", "ffs_tx", "incm_tx", "rsdnt_tx").sumOf { row.number(it) },
        )
    }

    private suspend fun overseasTrades(from: LocalDate, to: LocalDate): TradePage {
        val pages = client.fetch(
            KbReadApi.US_TRADES,
            mapOf(
                "strt_ordr_dt" to from.compact(), "end_ordr_dt" to to.compact(), "ccls_clsf" to "1",
                "trd_clsf" to "99", "stnd_is_cd" to "", "dl_clsf" to "0", "nxt_key" to "",
            ),
        )
        val trades = pages.rows("Record1")
            .filter { it.number("ccls_q_p6") != 0.0 && it.text("crncy_cd") == Market.US.currency }
            .mapNotNull { row ->
                val quantity = row.number("ccls_q_p6")
                val price = row.number("frgn_ccls_prc_p6")
                Trade(
                    market = Market.US,
                    date = row.text("ordr_dt"),
                    number = row.text("ordr_no"),
                    symbol = row.text("shrt_is_cd"),
                    name = row.text("shrt_is_nm"),
                    side = sideOf(row.text("dl_clsf_nm")) ?: return@mapNotNull null,
                    description = row.text("dl_clsf_nm"),
                    quantity = quantity,
                    price = price,
                    amount = quantity * price,
                    cost = null,
                )
            }
        return TradePage(trades.withUniqueNumbers().sortedByDescending { it.date }, pages.truncated)
    }
}
