package whybuy.kis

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
import whybuy.Server
import whybuy.Trade
import whybuy.TradePage
import whybuy.TradeSide
import whybuy.number
import whybuy.text

class KisAccountSource(private val client: KisClient) : AccountSource {
    private val mock get() = client.server == Server.MOCK

    /** 계좌번호를 알려주는 API가 없다. 사용자가 적은 번호로 잔고가 조회되는지 확인한다. */
    override suspend fun accountNumber(): String {
        balance(maxPages = 1)
        return client.accountNumber
    }

    override suspend fun domestic(): DomesticAccount {
        val balance = balance()
        val orderable = client.fetch(
            KisReadApi.DOMESTIC_ORDERABLE,
            // 종목과 단가를 비우면 수량 없이 금액만 계산한다.
            mapOf(
                "PDNO" to "", "ORD_UNPR" to "", "ORD_DVSN" to "01",
                "CMA_EVLU_AMT_ICLD_YN" to "N", "OVRS_ICLD_YN" to "N",
            ),
            maxPages = 1,
        ).rows("output").firstOrNull()
        val summary = balance.rows("output2").firstOrNull() ?: JsonObject(emptyMap())
        return DomesticAccount(
            deposit = summary.number("dnca_tot_amt"),
            depositD2 = summary.number("prvs_rcdl_excc_amt"),
            orderable = orderable?.number("ord_psbl_cash") ?: 0.0,
            invested = summary.number("pchs_amt_smtl_amt"),
            value = summary.number("evlu_amt_smtl_amt"),
            profit = summary.number("evlu_pfls_smtl_amt"),
            // 전량 매도한 종목도 며칠 동안 수량 0으로 내려온다.
            holdings = balance.rows("output1").filter { it.number("hldg_qty") != 0.0 }.mapIndexed { index, row ->
                Holding(
                    market = Market.KR,
                    symbol = row.text("pdno"),
                    name = row.text("prdt_name"),
                    quantity = row.number("hldg_qty"),
                    averagePrice = row.number("pchs_avg_pric"),
                    currentPrice = row.number("prpr"),
                    value = row.number("evlu_amt"),
                    profit = row.number("evlu_pfls_amt"),
                    profitRate = row.number("evlu_pfls_rt"),
                    valueKrw = row.number("evlu_amt"),
                    lot = "$index",
                )
            },
        )
    }

    private suspend fun balance(maxPages: Int = 20) = client.fetch(
        KisReadApi.DOMESTIC_BALANCE,
        mapOf(
            "AFHR_FLPR_YN" to "N", "OFL_YN" to "", "INQR_DVSN" to "02", "UNPR_DVSN" to "01",
            "FUND_STTL_ICLD_YN" to "N", "FNCG_AMT_AUTO_RDPT_YN" to "N", "PRCS_DVSN" to "00",
            "CTX_AREA_FK100" to "", "CTX_AREA_NK100" to "",
        ),
        maxPages,
    )

    override suspend fun overseas(): OverseasAccount {
        // 모의투자에서는 종목이 빠진 채 성공으로 응답하므로, 빈 계좌처럼 보이지 않게 막는다.
        if (mock) throw KisException(null, "한국투자증권 모의투자는 미국 주식 잔고 조회를 지원하지 않습니다.")
        val balance = client.fetch(
            KisReadApi.US_BALANCE,
            mapOf("WCRC_FRCR_DVSN_CD" to "02", "NATN_CD" to "840", "TR_MKET_CD" to "00", "INQR_DVSN_CD" to "00"),
        )
        val rows = balance.rows("output1").filter { it.number("ccld_qty_smtl1") != 0.0 }
        fun krw(field: String) = rows.sumOf { it.number(field) * it.number("bass_exrt") }
        return OverseasAccount(
            cash = balance.rows("output2").distinctBy { it.text("crcy_cd") }
                .map { ForeignCash(it.text("crcy_cd"), it.number("frcr_dncl_amt_2")) }
                .filter { it.amount != 0.0 && it.currency != "KRW" },
            investedKrw = krw("frcr_pchs_amt"),
            valueUsd = rows.sumOf { it.number("frcr_evlu_amt2") },
            valueKrw = krw("frcr_evlu_amt2"),
            profitKrw = krw("evlu_pfls_amt2"),
            holdings = rows.mapIndexed { index, row ->
                Holding(
                    market = Market.US,
                    symbol = row.text("pdno"),
                    name = row.text("prdt_name"),
                    quantity = row.number("ccld_qty_smtl1"),
                    averagePrice = row.number("avg_unpr3"),
                    currentPrice = row.number("ovrs_now_pric1"),
                    value = row.number("frcr_evlu_amt2"),
                    profit = row.number("evlu_pfls_amt2"),
                    profitRate = row.number("evlu_pfls_rt1"),
                    valueKrw = row.number("frcr_evlu_amt2") * row.number("bass_exrt"),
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

    /** 최근 3개월과 그 이전은 서로 다른 API로 조회해야 한다. */
    private suspend fun domesticTrades(from: LocalDate, to: LocalDate): TradePage {
        val recentFrom = to.minus(DatePeriod(months = 3))
        val pages = buildList {
            add(domesticTradePages(KisReadApi.DOMESTIC_TRADES, maxOf(from, recentFrom), to))
            if (from < recentFrom) {
                add(domesticTradePages(KisReadApi.DOMESTIC_OLD_TRADES, from, recentFrom.minus(DatePeriod(days = 1))))
            }
        }
        return TradePage(
            pages.flatMap { it.rows("output1") }.filter { it.number("tot_ccld_qty") != 0.0 }.map { row ->
                trade(
                    row, Market.KR,
                    quantity = row.number("tot_ccld_qty"),
                    price = row.number("avg_prvs"),
                    amount = row.number("tot_ccld_amt"),
                )
            },
            truncated = pages.any { it.truncated },
        )
    }

    private suspend fun domesticTradePages(api: KisReadApi, from: LocalDate, to: LocalDate) = client.fetch(
        api,
        mapOf(
            "INQR_STRT_DT" to from.compact(), "INQR_END_DT" to to.compact(),
            "SLL_BUY_DVSN_CD" to "00", "PDNO" to "", "CCLD_DVSN" to "01",
            "INQR_DVSN" to "00", "INQR_DVSN_3" to "00", "INQR_DVSN_1" to "",
            "ORD_GNO_BRNO" to "", "ODNO" to "",
            // 대체거래소에서 체결된 거래도 포함한다. 모의투자는 KRX만 있다.
            "EXCG_ID_DVSN_CD" to if (mock) "KRX" else "ALL",
            "CTX_AREA_FK100" to "", "CTX_AREA_NK100" to "",
        ),
    )

    private suspend fun overseasTrades(from: LocalDate, to: LocalDate): TradePage {
        val pages = client.fetch(
            KisReadApi.US_TRADES,
            mapOf(
                "ORD_STRT_DT" to from.compact(), "ORD_END_DT" to to.compact(), "SLL_BUY_DVSN" to "00",
                // 모의투자는 조건 없이 전체 조회만 된다. 실전의 NASD는 미국 시장 전체를 뜻한다.
                "PDNO" to if (mock) "" else "%",
                "CCLD_NCCS_DVSN" to if (mock) "00" else "01",
                "OVRS_EXCG_CD" to if (mock) "" else "NASD",
                "SORT_SQN" to if (mock) "DS" else "AS",
                "ORD_DT" to "", "ORD_GNO_BRNO" to "", "ODNO" to "",
                "CTX_AREA_FK200" to "", "CTX_AREA_NK200" to "",
            ),
        )
        val trades = pages.rows("output")
            .filter { it.number("ft_ccld_qty") != 0.0 && it.text("tr_crcy_cd") == Market.US.currency }
            .map { row ->
                trade(
                    row, Market.US,
                    quantity = row.number("ft_ccld_qty"),
                    price = row.number("ft_ccld_unpr3"),
                    amount = row.number("ft_ccld_amt3"),
                )
            }
        return TradePage(trades.sortedByDescending { it.date }, pages.truncated)
    }

    private fun trade(row: JsonObject, market: Market, quantity: Double, price: Double, amount: Double) = Trade(
        market = market,
        date = row.text("ord_dt"),
        // 주문번호는 지점마다, 날마다 다시 시작한다.
        number = "${row.text("ord_gno_brno")}-${row.text("odno")}",
        symbol = row.text("pdno"),
        name = row.text("prdt_name"),
        side = when (row.text("sll_buy_dvsn_cd")) {
            "01" -> TradeSide.SELL
            "02" -> TradeSide.BUY
            else -> TradeSide.OTHER
        },
        description = row.text("sll_buy_dvsn_cd_name"),
        quantity = quantity,
        price = price,
        amount = amount,
        cost = null,
    )

    private fun LocalDate.compact() = toString().replace("-", "")
}
