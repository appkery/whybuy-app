package whybuy.nh

import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.JsonObject
import whybuy.AccountSource
import whybuy.DomesticAccount
import whybuy.ForeignCash
import whybuy.Holding
import whybuy.Market
import whybuy.OverseasAccount
import whybuy.Server
import whybuy.Trade
import whybuy.TradePage
import whybuy.broker.BrokerException
import whybuy.broker.compact
import whybuy.broker.isDate
import whybuy.broker.koreanSymbol
import whybuy.broker.sideOf
import whybuy.broker.withUniqueNumbers
import whybuy.number
import whybuy.text

class NhAccountSource(private val client: NhClient) : AccountSource {
    private val account get() = "act_no" to client.credentials.account

    /** 키 하나로 여러 계좌를 조회할 수 있어, 사용자가 적은 번호가 그중 하나인지 확인한다. */
    override suspend fun accountNumber(): String {
        val types = if (client.credentials.server == Server.REAL) setOf("01", "02") else setOf("03")
        val number = client.credentials.account
        val found = client.fetch(NhReadApi.ACCOUNTS).rows("Output_0").find { it.text("acct_no") == number }
            ?: throw BrokerException(null, "이 키로 조회할 수 있는 계좌 중에 입력한 계좌번호가 없습니다. 11자리를 확인하세요.")
        if (found.text("acct_type") !in types) {
            throw BrokerException(null, "실전투자 계좌인지 모의투자 계좌인지를 확인하세요.")
        }
        return number
    }

    override suspend fun domestic(): DomesticAccount {
        val balance = client.fetch(
            NhReadApi.BALANCE,
            mapOf(
                account, "bnc_bse_cd" to "5", "ltg_aot_dit_cd" to "9", "aet_bse" to "2",
                "qut_dit_cd" to "UNT", "aly_qut_cd" to "1",
            ),
        ).complete()
        // 합계는 잔고를 끝까지 조회한 다음에 나온다.
        val summary = balance.rows("Output_0").lastOrNull()
        val rows = balance.rows("Output_1").filter { it.number("itg_bnc_qty") != 0.0 }
        val value = rows.sumOf { it.number("eal_amt") }
        val profit = rows.sumOf { it.number("eal_pls_amt") }
        return DomesticAccount(
            deposit = summary?.number("dca"),
            depositD2 = summary?.number("nxt2_dd_dca"),
            orderable = summary?.number("orr_pbl_amt4"),
            invested = value - profit,
            value = value,
            profit = profit,
            holdings = rows.mapIndexed { index, row ->
                Holding(
                    market = Market.KR,
                    symbol = koreanSymbol(row.text("iem_cd")),
                    name = row.text("iem_nm"),
                    quantity = row.number("itg_bnc_qty"),
                    averagePrice = row.number("phs_pr"),
                    currentPrice = row.number("now_pr"),
                    value = row.number("eal_amt"),
                    profit = row.number("eal_pls_amt"),
                    profitRate = row.number("pft_rt"),
                    valueKrw = row.number("eal_amt"),
                    lot = "$index",
                )
            },
        )
    }

    override suspend fun overseas(): OverseasAccount {
        val balance = client.fetch(
            NhReadApi.US_BALANCE,
            mapOf(
                account, "qut_iqr_dit_cd" to "9", "fc_sec_trd_nat_cd" to "200",
                "cur_cd" to Market.US.currency, "xns_dit_cd" to "0",
            ),
        ).complete()
        val rows = balance.rows("Output_1").filter { it.number("cns_bse_bnc_qty") != 0.0 }
        return OverseasAccount(
            cash = listOfNotNull(balance.rows("Output_0").lastOrNull()?.number("fc_dca"))
                .filter { it != 0.0 }.map { ForeignCash(Market.US.currency, it) },
            investedKrw = rows.sumOf { it.number("krw_abk_amt") },
            valueUsd = rows.sumOf { it.number("fc_eal_amt") },
            valueKrw = rows.sumOf { it.number("krw_eal_amt") },
            profitKrw = rows.sumOf { it.number("krw_eal_pls_amt") },
            holdings = rows.mapIndexed { index, row ->
                Holding(
                    market = Market.US,
                    symbol = row.text("iem_cd"),
                    name = row.text("iem_nm"),
                    quantity = row.number("cns_bse_bnc_qty"),
                    averagePrice = row.number("fc_phs_uit_pr"),
                    currentPrice = row.number("fc_sec_end_pr"),
                    value = row.number("fc_eal_amt"),
                    profit = row.number("fc_eal_pls_amt"),
                    profitRate = row.number("eal_pft_rt"),
                    valueKrw = row.number("krw_eal_amt"),
                    lot = "$index",
                )
            },
        )
    }

    override suspend fun trades(market: Market, from: LocalDate, to: LocalDate): TradePage {
        val period = mapOf(account, "iqr_sta_dt" to from.compact(), "iqr_end_dt" to to.compact())
        val pages = when (market) {
            Market.KR -> client.fetch(
                NhReadApi.TRADES,
                // 순번을 붙이는 순서가 바뀌지 않게 항상 오래된 거래부터 받는다.
                period + mapOf("iqr_tp_cd" to "1", "iqr_rge_cd" to "1", "iem_llf_cd" to "01", "act_trd_dtl_cd" to "03"),
            )
            Market.US -> client.fetch(
                NhReadApi.US_TRADES,
                period + mapOf("act_trd_cfc_cd" to "00", "iem_mlf_cd" to "00001", "iem_cd" to ""),
            )
            Market.CRYPTO, Market.PENSION -> return TradePage(emptyList(), truncated = false)
        }
        val trades = pages.rows("Output_0").filter { it.number("trd_qty") != 0.0 }
            .mapNotNull { if (market == Market.KR) domesticTrade(it) else overseasTrade(it) }
        return TradePage(trades.withUniqueNumbers().sortedByDescending { it.date }, pages.truncated)
    }

    /** 원장의 거래일은 결제일일 수 있어 실제 거래한 날이 있으면 그날을 쓴다. */
    private fun dateOf(row: JsonObject) = row.text("ral_trd_dt").takeIf(::isDate) ?: row.text("trd_dt")

    private fun domesticTrade(row: JsonObject): Trade? {
        val side = sideOf(row.text("sps_cd_krl_anm")) ?: return null
        val symbol = koreanSymbol(row.text("iem_cd"))
        val quantity = row.number("trd_qty")
        val price = row.number("trd_uit_pr")
        return Trade(
            market = Market.KR,
            date = dateOf(row),
            // 거래번호를 주지 않아 거래 내용으로 만든다.
            number = "$symbol-$side-$quantity-$price",
            symbol = symbol,
            name = row.text("iem_nm"),
            side = side,
            description = row.text("sps_cd_krl_anm"),
            quantity = quantity,
            price = price,
            amount = row.number("trd_amt"),
            cost = row.number("trd_orn_fee") + row.number("tax_sum"),
        )
    }

    private fun overseasTrade(row: JsonObject): Trade? {
        val side = sideOf(row.text("act_trd_tp_nm"), row.text("sps_cd_nm")) ?: return null
        if (row.text("cur_cd_nm") != Market.US.currency) return null
        return Trade(
            market = Market.US,
            date = dateOf(row),
            // 일련번호는 원장의 거래일마다 다시 시작한다.
            number = "${row.text("trd_dt")}-${row.text("trd_sno")}",
            symbol = row.text("iem_cd").ifBlank { row.text("oss_iem_cd") },
            name = row.text("iem_krl_nm").ifBlank { row.text("oss_iem_nm") },
            side = side,
            description = row.text("sps_cd_nm").ifBlank { row.text("act_trd_tp_nm") },
            quantity = row.number("trd_qty"),
            price = row.number("trd_uit_pr"),
            amount = row.number("fc_trd_amt"),
            // 국내 수수료는 원화라 달러 수수료와 더할 수 없다.
            cost = if (row.number("dmt_fee") != 0.0) null
            else row.number("ose_fee") + row.number("abd_sdr_xps_fc_amt") + row.number("fc_tax_sum"),
        )
    }
}
