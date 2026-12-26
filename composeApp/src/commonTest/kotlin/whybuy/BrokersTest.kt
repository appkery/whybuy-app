package whybuy

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import whybuy.broker.BrokerException
import whybuy.broker.KeyGates
import whybuy.broker.saysDone
import whybuy.db.DbAccountSource
import whybuy.db.DbClient
import whybuy.db.DbReadApi
import whybuy.kb.KbAccountSource
import whybuy.kb.KbClient
import whybuy.kb.KbReadApi
import whybuy.ls.LsAccountSource
import whybuy.ls.LsClient
import whybuy.meritz.MeritzAccountSource
import whybuy.meritz.MeritzClient
import whybuy.nh.NhAccountSource
import whybuy.nh.NhClient
import whybuy.toss.TossAccountSource
import whybuy.toss.TossClient

/** 필드 이름은 각 증권사의 공식 명세를 따르고, 값은 지어낸 것이다. */
class BrokersTest {
    private class Sent(val request: HttpRequestData, val body: String) {
        val path get() = request.url.encodedPath
        val query get() = request.url.parameters
        fun header(name: String) = request.headers[name]
    }

    private val sent = mutableListOf<Sent>()
    private val calls get() = sent.filter { it.path != "/oauth2/token" }
    private val gates = KeyGates()
    private var issued = 0
    private val from = LocalDate(2026, 12, 1)
    private val to = LocalDate(2026, 12, 26)

    private fun source(
        broker: Broker,
        server: Server = Server.REAL,
        account: String = "12345678901",
        handle: MockRequestHandleScope.(Sent) -> HttpResponseData,
    ): AccountSource {
        val http = HttpClient(MockEngine { request ->
            val current = Sent(request, request.body.toByteArray().decodeToString()).also { sent += it }
            if (current.path != "/oauth2/token") handle(current)
            else if (broker == Broker.KB) respond(kb(""""access_token":"t${++issued}""""))
            else respond("""{"access_token":"t${++issued}","expires_in":86400}""")
        })
        val key = Credentials(server, "key", "secret", broker, account)
        return when (broker) {
            Broker.LS -> LsAccountSource(LsClient(http, key, gates)) { to }
            Broker.DB -> DbAccountSource(DbClient(http, key, gates))
            Broker.NH -> NhAccountSource(NhClient(http, key, gates))
            Broker.TOSS -> TossAccountSource(TossClient(http, key, gates))
            Broker.MERITZ -> MeritzAccountSource(MeritzClient(http, key, gates, "0011AABBCCDD"))
            Broker.KB -> KbAccountSource(KbClient(http, key, gates))
            else -> error("다른 테스트에서 확인한다")
        }
    }

    private fun kb(body: String, flag: String = "A", message: String = "정상적으로 조회되었습니다.") =
        """{"dataHeader":{"resultCode":"200","processFlag":"$flag","processCode":"0011","processMessage":"$message"},"dataBody":{$body}}"""

    private fun DomesticAccount.cash() = listOf(deposit, depositD2, orderable)
    private fun DomesticAccount.totals() = listOf(invested, value, profit)
    private fun OverseasAccount.totals() = listOf(investedKrw, valueUsd, valueKrw, profitKrw)

    // --- 공통 ---

    @Test
    fun accountsWithSameKeyShareOneToken() = runTest {
        val handle: MockRequestHandleScope.(Sent) -> HttpResponseData =
            { respond("""{"Output_0":[{"acct_no":"11111111111","acct_type":"01"},{"acct_no":"22222222222","acct_type":"01"}]}""") }
        val accounts = listOf("11111111111", "22222222222").map { source(Broker.NH, account = it, handle = handle) }
        assertEquals(listOf("11111111111", "22222222222"), accounts.map { async { it.accountNumber() } }.awaitAll())
        assertEquals(1, issued)
    }

    @Test
    fun renewsExpiredTokenOnlyOnce() = runTest {
        val source = source(Broker.TOSS) {
            respond("""{"error":{"code":"expired-token","message":"만료"}}""", HttpStatusCode.Unauthorized)
        }
        assertFailsWith<BrokerException> { source.accountNumber() }
        assertEquals(listOf("Bearer t1", "Bearer t2"), calls.map { it.header("authorization") })
    }

    @Test
    fun connectionErrorHidesKeys() = runTest {
        val http = HttpClient(MockEngine { error("https://host/?appkey=key&appsecretkey=secret") })
        val source = NhAccountSource(NhClient(http, Credentials(Server.REAL, "key", "secret", Broker.NH, "1"), gates))
        assertFalse("secret" in assertFailsWith<BrokerException> { source.accountNumber() }.message!!)
    }

    @Test
    fun tellsEmptyResultFromError() {
        listOf("조회가 완료되었습니다.", "조회할 자료가 없습니다.", "조회내역이 없습니다.", "해당 자료가 존재하지 않습니다.")
            .forEach { assertTrue(saysDone(it), it) }
        listOf("종목코드 항목을 입력하세요.", "비정상 요청입니다.", "조회 권한이 없습니다.", "")
            .forEach { assertFalse(saysDone(it), it) }
    }

    @Test
    fun rejectsMockKeyConnectedAsReal() = runTest {
        for (broker in listOf(Broker.LS, Broker.DB)) {
            val source = source(broker) {
                respond("""{"rsp_cd":"00000","rsp_msg":"모의투자 조회가 완료되었습니다.","Out1":{},"CSPAQ12200OutBlock1":{"AcntNo":"1"},"CSPAQ12200OutBlock2":{}}""")
            }
            assertTrue("모의투자용 키" in assertFailsWith<BrokerException> { source.accountNumber() }.message!!)
        }
    }

    @Test
    fun readApisHaveNoOrders() {
        // 토스증권만 주문 목록과 주문 접수의 주소가 같아 GET으로만 부르는지 따로 확인한다.
        assertTrue(DbReadApi.entries.all { "/inquiry/" in it.path })
        assertTrue(KbReadApi.entries.none { it.id.drop(2).startsWith("am") || it.id.drop(2).startsWith("ao") })
    }

    // --- LS증권 ---

    @Test
    fun lsReadsDomesticAcrossPages() = runTest {
        val account = source(Broker.LS) { call ->
            if (call.header("tr_cd") == "CSPAQ12200") {
                respond("""{"rsp_cd":"00136","CSPAQ12200OutBlock2":{"Dps":1000,"D2Dps":2000,"MnyOrdAbleAmt":3000}}""")
            } else {
                val first = """"cts_expcode":""""" in call.body
                val (code, next) = if (first) "005930" to "005930" else "035420" to ""
                respond(
                    """{"rsp_cd":"00000","t0424OutBlock":{"cts_expcode":"$next"},"t0424OutBlock1":[{"expcode":"$code","hname":"종목",
                    "janqty":2,"pamt":100,"mamt":200,"price":150,"appamt":300,"dtsunik":100,"sunikrt":"50.00"}]}""",
                )
            }
        }.domestic()

        assertEquals(listOf<Double?>(1_000.0, 2_000.0, 3_000.0), account.cash())
        assertEquals(listOf(400.0, 600.0, 200.0), account.totals())
        assertEquals(listOf("005930", "035420"), account.holdings.map { it.symbol })
        assertEquals("Y", calls[1].header("tr_cont"))
    }

    @Test
    fun lsReadsOverseasAndTrades() = runTest {
        val source = source(Broker.LS) { call ->
            if (call.header("tr_cd") == "COSOQ00201") respond(
                """{"rsp_cd":"00136","COSOQ00201OutBlock2":{},"COSOQ00201OutBlock3":[{"CrcyCode":"USD","FcurrDps":"12.34"}],
                "COSOQ00201OutBlock4":{"CrcyCode":"USD","ShtnIsuNo":"AAPL","JpnMktHanglIsuNm":"애플","AstkBalQty":"2","FcstckUprc":"200",
                "OvrsScrtsCurpri":"250","FcurrEvalAmt":"500","FcurrEvalPnlAmt":"100","PnlRat":"25","StkConvEvalAmt":700000,"ConvEvalPnlAmt":140000}}""",
            ) else respond(
                """{"rsp_cd":"00136","CDPCQ04700OutBlock3":[
                {"TrdDt":"20261204","OrdDt":"20261202","TrdNo":7,"TpCodeNm":"매매","SmryNm":"주식매도","CancTpNm":"","IsuNo":"A005930","IsuNm":"삼성전자",
                "TrdQty":3,"TrdUprc":100,"TrdAmt":300,"CmsnAmt":1,"TaxSumAmt":2,"Trtax":2},
                {"TrdDt":"20261204","TrdNo":8,"SmryNm":"배당금","TrdQty":1},
                {"TrdDt":"20261204","TrdNo":9,"SmryNm":"주식매수","CancTpNm":"취소","TrdQty":1}]}""",
            )
        }
        val us = source.overseas()
        assertEquals(listOf(560_000.0, 500.0, 700_000.0, 140_000.0), us.totals())
        assertEquals(listOf(ForeignCash("USD", 12.34)), us.cash)
        val trade = source.trades(Market.KR, from, to).trades.single()
        assertEquals(listOf("20261202", "7", "005930", TradeSide.SELL, 3.0), listOf(trade.date, trade.number, trade.symbol, trade.side, trade.cost))
    }

    @Test
    fun lsReportsServerMessage() = runTest {
        val source = source(Broker.LS) { respond("""{"rsp_cd":"01900","rsp_msg":"서비스 신청이 필요합니다."}""") }
        val error = assertFailsWith<BrokerException> { source.accountNumber() }
        assertEquals("01900" to "서비스 신청이 필요합니다.", error.code to error.message)
    }

    // --- DB증권 ---

    @Test
    fun dbReadsDomesticAndOverseas() = runTest {
        val source = source(Broker.DB) { call ->
            when {
                call.path.endsWith("/acnt-deposit") -> respond("""{"rsp_cd":"00000","Out1":{"DpsBalAmt":1000,"PrsmptDpsD2":2000}}""")
                call.path.endsWith("/kr-stock/inquiry/balance") -> respond(
                    """{"rsp_cd":"00000","Out1":[{"IsuNo":"A005930","IsuNm":"삼성전자","BalQty0":2,"NowPrc":150,"PchsAmt":200,"EvalAmt":300,"EvalPnlAmt":100},
                    {"IsuNo":"A035420","BalQty0":0}]}""",
                )
                """"TrxTpCode":"1"""" in call.body -> respond("""{"rsp_cd":"00000","Out1":[{"CrcyCode":"USD","FcurrDps":5.5}]}""")
                else -> respond(
                    """{"rsp_cd":"00000","Out2":[{"AstkIsuNo":"AAPL","AstkHanglIsuNm":"애플","CrcyCode":"USD","AstkExecBaseQty":2,"AstkAvrPchsPrc":200,
                    "AstkNowPrc":250,"AstkBuyAmt":400,"WonAmt3":560000,"AstkEvalAmt":500,"WonAmt4":700000,"AstkEvalPnlAmt":100,"WonAmt5":140000}]}""",
                )
            }
        }
        val kr = source.domestic()
        assertEquals(listOf(1_000.0, 2_000.0, null), kr.cash())
        assertEquals(listOf("005930", 100.0, 50.0), kr.holdings.single().let { listOf(it.symbol, it.averagePrice, it.profitRate) })
        val us = source.overseas()
        assertEquals(listOf(560_000.0, 500.0, 700_000.0, 140_000.0), us.totals())
        assertEquals(listOf(ForeignCash("USD", 5.5)), us.cash)
    }

    @Test
    fun dbSplitsLongPeriodAndFollowsPages() = runTest {
        var number = 0
        val page = source(Broker.DB) { call ->
            val more = call.header("cont_yn") == "N" && calls.size == 1
            respond(
                """{"rsp_cd":"00000","Out1":{"TrdDt":"202612${10 + ++number}","TrdNo":$number,"TpCodeNm":"매수","IsuNo":"A005930","TrdQty":1,"TrdUprc":100,"TrdAmt":100}}""",
                headers = if (more) headersOf("cont_yn" to listOf("Y"), "cont_key" to listOf("next")) else headersOf("cont_yn", "N"),
            )
        }.trades(Market.KR, LocalDate(2025, 12, 26), LocalDate(2026, 12, 26))

        assertEquals("next", calls[1].header("cont_key"))
        val periods = calls.map { Regex("\"Qry(?:Srt|End)Dt\":\"(\\d+)\"").findAll(it.body).map { m -> m.groupValues[1] }.toList() }.distinct()
        assertEquals(listOf(listOf("20251226", "20260625"), listOf("20260626", "20261225"), listOf("20261226", "20261226")), periods)
        assertEquals(4, page.trades.size)
        assertFalse(page.truncated)
    }

    // --- NH투자증권 ---

    @Test
    fun nhUsesLiveServerForTokenAndAccountsOfMock() = runTest {
        val source = source(Broker.NH, Server.MOCK) { call ->
            if (call.path == "/n2/acctinfo") respond("""{"Output_0":[{"acct_no":"12345678901","acct_type":"03"}]}""")
            else respond(
                if (call.header("cts") == null) """{"Output_1":[{"iem_cd":"005930","iem_nm":"삼성전자","itg_bnc_qty":2,"phs_pr":100,"now_pr":150,"eal_amt":300,"eal_pls_amt":100,"pft_rt":50}]}"""
                else """{"Output_0":{"dca":1000,"nxt2_dd_dca":2000,"orr_pbl_amt4":3000}}""",
                headers = if (call.header("cts") == null) headersOf("cts" to listOf("k1"), "cts_flag" to listOf("Y")) else headersOf("cts_flag", "N"),
            )
        }
        assertEquals("12345678901", source.accountNumber())
        val account = source.domestic()
        assertEquals(listOf<Double?>(1_000.0, 2_000.0, 3_000.0), account.cash())
        assertEquals(listOf(200.0, 300.0, 100.0), account.totals())
        assertEquals(
            listOf("api.nhplug.com", "api.nhplug.com", "moapi.nhplug.com", "moapi.nhplug.com"),
            sent.map { it.request.url.host },
        )
    }

    @Test
    fun nhRejectsUnknownOrWrongServerAccount() = runTest {
        for (row in listOf("""{"acct_no":"99999999999","acct_type":"01"}""", """{"acct_no":"12345678901","acct_type":"03"}""")) {
            assertFailsWith<BrokerException> { source(Broker.NH) { respond("""{"Output_0":[$row]}""") }.accountNumber() }
        }
    }

    @Test
    fun nhNumbersIdenticalTradesApart() = runTest {
        val row = """{"trd_dt":"20261204","ral_trd_dt":"20261202","iem_cd":"005930","iem_nm":"삼성전자","trd_qty":1,"trd_uit_pr":100,"trd_amt":100,"trd_orn_fee":1,"tax_sum":0,"sps_cd_krl_anm":"현금매수"}"""
        val trades = source(Broker.NH) { respond("""{"Output_0":[$row,$row]}""") }.trades(Market.KR, from, to).trades
        assertEquals(2, trades.map { it.key }.distinct().size)
        assertEquals("20261202", trades.first().date)
    }

    @Test
    fun nhEmptyBlocksMeanNoTrades() = runTest {
        val source = source(Broker.NH) { respond("""{"rsp_cd":"00166","rsp_msg":"조회할 자료가 없습니다."}""") }
        assertTrue(source.trades(Market.US, from, to).trades.isEmpty())
    }

    // --- 토스증권 ---

    @Test
    fun tossReadsAccountsAndTrades() = runTest {
        val source = source(Broker.TOSS, account = "") { call ->
            when (call.path) {
                "/api/v1/accounts" -> respond("""{"result":[{"accountNo":"12345678901","accountSeq":3,"accountType":"BROKERAGE"}]}""")
                "/api/v1/holdings" -> respond(
                    """{"result":{"items":[{"symbol":"005930","name":"삼성전자","marketCountry":"KR","quantity":"2","lastPrice":"150","averagePurchasePrice":"100",
                    "marketValue":{"purchaseAmount":"200","amount":"300"},"profitLoss":{"amount":"100","rate":"0.5"}},
                    {"symbol":"AAPL","name":"애플","marketCountry":"US","quantity":"1.5","lastPrice":"250","averagePurchasePrice":"200",
                    "marketValue":{"purchaseAmount":"300","amount":"375"},"profitLoss":{"amount":"75","rate":"0.25"}}]}}""",
                )
                "/api/v1/buying-power" -> respond("""{"result":{"cashBuyingPower":"${if (call.query["currency"] == "KRW") 5000 else 7}"}}""")
                "/api/v1/exchange-rate" -> respond("""{"result":{"rate":"1410","midRate":"1400"}}""")
                "/api/v1/stocks" -> respond("""{"result":[{"symbol":"005930","name":"삼성전자"}]}""")
                else -> {
                    val order = if (call.query["cursor"] == null) "a" else "b"
                    respond(
                        """{"result":{"orders":[{"orderId":"$order","symbol":"005930","side":"BUY","currency":"KRW","orderedAt":"2026-12-02T09:00:00+09:00",
                        "execution":{"filledQuantity":"1","averageFilledPrice":"100","filledAmount":"100","commission":"1","tax":"0"}},
                        {"orderId":"x$order","symbol":"AAPL","side":"BUY","currency":"USD","execution":{"filledQuantity":"1"}},
                        {"orderId":"y$order","symbol":"005930","side":"BUY","currency":"KRW","execution":{"filledQuantity":"0"}}],
                        "nextCursor":${if (order == "a") "\"c1\"" else "null"},"hasNext":${order == "a"}}}""",
                    )
                }
            }
        }
        assertEquals("12345678901", source.accountNumber())
        val kr = source.domestic()
        assertEquals(listOf(null, null, 5_000.0), kr.cash())
        assertEquals(50.0, kr.holdings.single().profitRate)
        assertEquals(listOf(420_000.0, 375.0, 525_000.0, 105_000.0), source.overseas().totals())
        val trades = source.trades(Market.KR, from, to).trades
        assertEquals(listOf("a", "b"), trades.map { it.number })
        assertEquals(listOf("20261202", "삼성전자", 1.0), trades.first().let { listOf(it.date, it.name, it.cost) })
        assertTrue(calls.all { it.request.method == HttpMethod.Get })
        assertEquals("3", calls.last { it.path == "/api/v1/orders" }.header("X-Tossinvest-Account"))
        assertEquals(1, calls.count { it.path == "/api/v1/accounts" })
    }

    // --- 메리츠증권 ---

    @Test
    fun meritzReadsDomesticAndOverseas() = runTest {
        val source = source(Broker.MERITZ) { call ->
            when (call.path) {
                "/accounts/v1/me/deposit" -> respond("""{"rsp_cd":"5766","tr_cont":"0","data":{"tfam":1000,"d2_aft_tfam":2000,"oder_able_cash_amt":3000}}""")
                "/accounts/v1/me/holdings" -> respond(
                    """{"rsp_cd":"5766","tr_cont":"0","data":[{"iscd":"A005930","isnm":"삼성전자","pros_trgt_cls_code":"1","rmnd_qty":2,"byng_unpr":"100.00",
                    "psnt_prc":"150","vltn_amt":300,"vltn_prls_amt":100,"ert":"50.00000","byng_amt":200},{"iscd":"AAPL.OQ","pros_trgt_cls_code":"J","rmnd_qty":1}]}""",
                )
                "/accounts/v1/me/overseas/currencies" -> respond("""{"rsp_cd":"5766","data":[{"crcd":"USD","frcr_amt":"3.5"}]}""")
                else -> respond(
                    """{"rsp_cd":"5820","tr_cont":"0","data":[{"crcd":"USD","iscd":"AAPL.OQ","ovrs_stck_symb_iscd":"AAPL","isnm":"애플","rmnd_dqty":"2.0000000000",
                    "avrg_unpr":"200","vltn_prls_camt":"100","vltn_ert":"25.0000","psnt_prc":"250","byov_camt":"400","frcr_vltn_amt":"500.000","exrt":"1400"}]}""",
                )
            }
        }
        val kr = source.domestic()
        assertEquals(listOf<Double?>(1_000.0, 2_000.0, 3_000.0), kr.cash())
        assertEquals("005930", kr.holdings.single().symbol)
        val us = source.overseas()
        assertEquals(listOf(560_000.0, 500.0, 700_000.0, 140_000.0), us.totals())
        assertEquals("AAPL", us.holdings.single().symbol)
        assertTrue(calls.all { it.header("mac_address") == "0011AABBCCDD" && "12345678901" !in it.request.url.toString() })
    }

    @Test
    fun meritzKeepsSpacesInContinuationKey() = runTest {
        val key = "2026  key   "
        val trades = source(Broker.MERITZ) { call ->
            val more = call.query["tr_cont"] == null
            respond(
                """{"rsp_cd":"${if (more) "5762" else "5766"}","tr_cont":"${if (more) "1" else "0"}","tr_cont_key":"$key","data":[
                {"tr_date":"20261202","tran_srno":10,"smcd_name":"주식매수","iscd":"A005930","kor_isnm":"삼성전자","byng_unpr":"204,000","if_tr_qty":"10",
                "deal_fee":100,"cncl_yn":"N"},{"tr_date":"20261202","tran_srno":11,"smcd_name":"주식매수","iscd":"AAPL.OQ","if_tr_qty":"1"}]}""",
            )
        }.trades(Market.KR, from, to).trades
        assertEquals(key, calls[1].query["tr_cont_key"])
        assertEquals(listOf("10", "10#2"), trades.map { it.number })
        assertEquals(2_040_000.0, trades.first().amount)
    }

    @Test
    fun meritzReadsBusinessErrorFromHttp500() = runTest {
        val source = source(Broker.MERITZ) {
            respond("""{"rsp_cd":"0760","rsp_msg":"권한이 없습니다.","rsp_sub_msg":"상세"}""", HttpStatusCode.InternalServerError)
        }
        assertEquals("권한이 없습니다. 상세", assertFailsWith<BrokerException> { source.accountNumber() }.message)
        assertEquals(1, calls.size)
    }

    // --- KB증권 ---

    @Test
    fun kbReadsDomesticAndOverseas() = runTest {
        val source = source(Broker.KB) { call ->
            when (call.path.substringAfterLast('/')) {
                "ssqm0004" -> respond(kb(""""tdy_tfnd_amt":"000000000001000","nxt2_dy_tfnd":"000000000002000","ordr_psbl_csh":"000000000003000""""))
                "ssqm2952" -> respond(
                    kb(
                        """"Record1":[{"is_cd":"A005930","is_nm":"삼성전자","crncy_cd":"   ","hld_q":"000000000000003","nstmt_b_q":"000000000000001","nstmt_s_q":"000000000000002",
                        "hld_q_p6":"00000000.000000","byng_amt":"000000000000000200","byng_avr_prc":"0000000000100.00","now_prc":"0000000000150.00",
                        "val_amt":"000000000000000300","val_pl":"000000000000000100","val_yld":"000000050.00"}]""",
                    ),
                )
                "skqm3350" -> respond(kb(""""Record1":[{"crncy_cd":"KRW","fcrncy_tfnd":"1000"},{"crncy_cd":"USD","fcrncy_tfnd":"0000000000003.50"},{"crncy_cd":"   "}]"""))
                else -> respond(
                    kb(
                        """"nxt_key":"     ","Record2":[{"crncy_clsf_nm":"USD","is_cd":"NVDA","is_nm":"엔비디아","frgn_hld_q_p6":"000000002.000000","now_prc_p4":"00000000250.0000",
                        "byng_avr_prc_p4":"00000000200.0000","byng_amt":"0000000000400.00","yld":"000025.00","krw_val_amt":"000000000000700000",
                        "krw_exch_byng_amt":"000000000000560000","krw_exch_val_pl":"000000000140000"}]""",
                    ),
                )
            }
        }
        val kr = source.domestic()
        assertEquals(listOf<Double?>(1_000.0, 2_000.0, 3_000.0), kr.cash())
        assertEquals(2.0, kr.holdings.single().quantity)
        val us = source.overseas()
        assertEquals(listOf(560_000.0, 500.0, 700_000.0, 140_000.0), us.totals())
        assertEquals(100.0, us.holdings.single().profit)
        assertEquals(listOf(ForeignCash("USD", 3.5)), us.cash)
        assertEquals("bearer t1", calls.first().header("Authorization"))
    }

    @Test
    fun kbFollowsNextKeyAndReadsTrades() = runTest {
        val source = source(Broker.KB) { call ->
            val first = """"nxt_key":""""" in call.body
            respond(
                kb(
                    """"nxt_key":"${if (first) "k1" else "   "}","Record1":[{"dl_dt":"20261202","dl_sq":"${if (first) "0000000001" else "0000000002"}","smry_nm":"장내매수","stnd_is_cd":"A005930",
                    "is_nm":"삼성전자","q":"      3","dl_uprc":"   100","dl_amt":"     300","fee":"000000001","dl_tx":"  "},{"dl_dt":"20261202","smry_nm":"입금","q":"  "}]""",
                ),
            )
        }
        val trades = source.trades(Market.KR, from, to).trades
        assertEquals(listOf("0000000001", "0000000002"), trades.map { it.number })
        assertEquals(listOf("005930", 3.0, 300.0, 1.0), trades.first().let { listOf(it.symbol, it.quantity, it.amount, it.cost) })
    }

    @Test
    fun kbReadsErrorFromHttp200() = runTest {
        val source = source(Broker.KB) { respond(kb("", flag = "B", message = "서비스 이용 권한이 없습니다.")) }
        assertEquals("서비스 이용 권한이 없습니다.", assertFailsWith<BrokerException> { source.accountNumber() }.message)
        assertNull(sent.find { "12345678901" in it.body })
    }
}
