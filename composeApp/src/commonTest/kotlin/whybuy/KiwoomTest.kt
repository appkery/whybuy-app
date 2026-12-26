package whybuy

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.content.TextContent
import io.ktor.http.headersOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import whybuy.kiwoom.KiwoomAccountSource
import whybuy.kiwoom.KiwoomClient
import whybuy.kiwoom.KiwoomException

private const val OK = """"return_code":0,"return_msg":"정상""""

/** 응답 예시는 키움 공식 명세(kiwoom_api_spec.json)의 값을 줄인 것이다. */
class KiwoomTest {
    private val requests = mutableListOf<HttpRequestData>()
    private val dataRequests get() = requests.filter { it.headers["api-id"] != null }
    private var tokens = 0

    private fun source(
        server: Server = Server.MOCK,
        handle: MockRequestHandleScope.(id: String, request: HttpRequestData) -> HttpResponseData,
    ): AccountSource {
        val engine = MockEngine { request ->
            requests += request
            if (request.url.encodedPath == "/oauth2/token") respond("""{"token":"t${++tokens}",$OK}""")
            else handle(request.headers["api-id"]!!, request)
        }
        return KiwoomAccountSource(KiwoomClient(HttpClient(engine), Credentials(server, "key", "secret")))
    }

    @Test
    fun readsDomesticBalance() = runTest {
        val account = source { id, _ ->
            if (id == "kt00001") respond("""{"entr":"000000000017534","d2_entra":"-00000000012550","ord_alow_amt":"000000000085341",$OK}""")
            else respond(
                """{"tot_pur_amt":"000000017598258","tot_evlt_amt":"000000025789890","tot_evlt_pl":"000000008138825",
                "acnt_evlt_remn_indv_tot":[{"stk_cd":"A005930","stk_nm":"삼성전자","evltv_prft":"-00000000196888",
                "prft_rt":"-52.71","pur_pric":"000000000124500","rmnd_qty":"000000000000003","cur_prc":"-00000059000",
                "evlt_amt":"000000000177000"}],$OK}""",
            )
        }.domestic()

        assertEquals(17_534.0, account.deposit)
        assertEquals(-12_550.0, account.depositD2)
        assertEquals(25_789_890.0, account.value)
        val holding = account.holdings.single()
        assertEquals("005930", holding.symbol)
        assertEquals(3.0, holding.quantity)
        assertEquals(59_000.0, holding.currentPrice)
        assertEquals(-196_888.0, holding.profit)
        assertTrue(requests.all { it.url.host == "mockapi.kiwoom.com" })
        assertEquals("Bearer t1", dataRequests.first().headers["authorization"])
        assertEquals("""{"qry_tp":"3"}""", (dataRequests.first().body as TextContent).text)
    }

    @Test
    fun readsOverseasBalance() = runTest {
        val account = source(Server.REAL) { id, _ ->
            if (id == "ust21120") respond("""{"result_list":[{"crnc_code":"USD","fx_entr":"18042404.02"},{"crnc_code":"JPY","fx_entr":"0.00"}],$OK}""")
            else respond(
                """{"tot_evlt_amt":"156464.6701","tot_evlt_amt_krw":"000000238530390","tot_pl_amt_krw":"-00000002438684",
                "result_list":[{"stk_cd":"AAPL","frgn_stk_nm":"애플","poss_qty":"000000000395","frgn_stk_book_uv":"282.1603",
                "now_pric":"275.2400","evlt_amt":"108719.8000","pl_amt":"-3283.9512","pl_rt":"-2.94","evlt_amt_krw":"000165743335"}],$OK}""",
            )
        }.overseas()

        assertEquals(listOf(ForeignCash("USD", 18_042_404.02)), account.cash)
        assertEquals(-2_438_684.0, account.profitKrw)
        assertEquals(395.0, account.holdings.single().quantity)
        assertEquals(282.1603, account.holdings.single().averagePrice)
        assertTrue(requests.all { it.url.host == "api.kiwoom.com" })
    }

    @Test
    fun showsUsEtfListedInKoreaAsUs() = runTest {
        val source = source { id, _ ->
            when (id) {
                "kt00018" -> respond(
                    """{"acnt_evlt_remn_indv_tot":[{"stk_cd":"A360750","stk_nm":"TIGER 미국S&P500","rmnd_qty":"2","evlt_amt":"40000"},
                    {"stk_cd":"A005930","stk_nm":"삼성전자","rmnd_qty":"1","evlt_amt":"80000"}],$OK}""",
                )
                "kt00015" -> respond("""{"trst_ovrl_trde_prps_array":[{"stk_cd":"A360750","stk_nm":"TIGER 미국S&P500"}],$OK}""")
                else -> respond("""{$OK}""")
            }
        }
        val holdings = source.domestic().holdings
        assertEquals(listOf(Market.US, Market.KR), holdings.map { it.group })
        // 원화로 거래하고, 적어 둔 이유도 이어진다.
        assertEquals("KRW", holdings.first().currency)
        assertEquals("stock:KR:360750", holdings.first().stockKey)
        val trade = source.trades(Market.KR, LocalDate(2026, 5, 1), LocalDate(2026, 5, 31)).trades.single()
        assertEquals(Market.US, trade.group)
        assertEquals("KRW", trade.currency)

        val (kr, us) = splitByGroup(
            Load.Ready(MarketRows(holdings)), Load.Failed("조회 실패"), { it.group },
        )
        assertEquals(listOf("005930"), kr.valueOrNull!!.rows.map { it.symbol })
        assertEquals(MarketRows(listOf(holdings.first()), listOf("조회 실패")), us.valueOrNull)
    }

    @Test
    fun hidesOnly508540() = runTest {
        for (reply in listOf(
            """{"return_code":508540,"return_msg":"조회할 수 없습니다"}""",
            """{"return_code":20,"return_msg":"[508540:조회할 수 없습니다]"}""",
        )) {
            val source = source { _, _ -> respond(reply) }
            val account = source.overseas()
            assertTrue(account.holdings.isEmpty() && account.cash.isEmpty())
            assertEquals(0.0, account.valueKrw)
            assertTrue(source.trades(Market.US, LocalDate(2026, 5, 1), LocalDate(2026, 5, 31)).trades.isEmpty())
            // 국내 잔고를 0원으로 잘못 보여주지 않는다.
            assertFailsWith<KiwoomException> { source.domestic() }
        }
        assertFailsWith<KiwoomException> {
            source { _, _ -> respond("""{"return_code":20,"return_msg":"다른 오류"}""") }.overseas()
        }
    }

    @Test
    fun followsContinuationAndPrefersExecutionDate() = runTest {
        val page = source { _, request ->
            val second = request.headers["next-key"] == "page2"
            val number = if (second) "000000002" else "000000001"
            respond(
                """{"trst_ovrl_trde_prps_array":[{"trde_dt":"20241121","cntr_dt":"20241119","trde_no":"$number",
                "io_tp_nm":"매도","rmrk_nm":"장내매도","stk_cd":"A005930","stk_nm":"삼성전자","trde_qty_jwa_cnt":"1",
                "trde_unit":"56,900","trde_amt":"000000000056900","cmsn":"000000000000010","trde_agri_tax":"000000000000102"}],$OK}""",
                headers = if (second) headersOf("cont-yn", "N")
                else headersOf("cont-yn" to listOf("Y"), "next-key" to listOf("page2")),
            )
        }.trades(Market.KR, LocalDate(2024, 11, 1), LocalDate(2024, 11, 30))

        assertEquals(2, page.trades.distinctBy { it.key }.size)
        assertEquals(false, page.truncated)
        val trade = page.trades.first()
        assertEquals("20241119", trade.date)
        assertEquals(TradeSide.SELL, trade.side)
        assertEquals(56_900.0, trade.price)
        assertEquals(112.0, trade.cost)
        assertEquals("Y", dataRequests.last().headers["cont-yn"])
    }

    @Test
    fun readsOverseasTrades() = runTest {
        val trade = source { _, _ ->
            respond(
                """{"result_list":[{"deal_dt":"20260511","rmrk_nm":"매수","deal_no":"000000001","stk_nm":"뱅크오브아메리카",
                "deal_qty":"20","fc_deal_tax":"0.00","stk_cd":"BAC","uv_exrt":"54.1300","fc_cmsn":"2.70","fc_deal_amt":"1082.60"}],$OK}""",
            )
        }.trades(Market.US, LocalDate(2026, 5, 1), LocalDate(2026, 5, 31)).trades.single()

        assertEquals(TradeSide.BUY, trade.side)
        assertEquals(1082.60, trade.amount)
        assertEquals(2.70, trade.cost)
    }

    @Test
    fun requestsYearOfTradesWithinServerLimits() = runTest {
        val source = source { _, _ -> respond("""{$OK}""") }
        val from = LocalDate(2025, 12, 26)
        val to = LocalDate(2026, 12, 26)
        source.trades(Market.KR, from, to)
        source.trades(Market.US, from, to)

        val (domestic, overseas) = dataRequests.map { (it.body as TextContent).text }
        for (body in listOf(domestic, overseas)) {
            assertTrue(""""strt_dt":"20251227","end_dt":"20261226"""" in body)
        }
        assertTrue(""""krw_repl_skip_yn":"N"""" in overseas)
    }

    @Test
    fun renewsExpiredTokenOnce() = runTest {
        val number = source { _, request ->
            if (request.headers["authorization"] == "Bearer t1")
                respond("""{"return_code":3,"return_msg":"인증에 실패했습니다[8005:Token이 유효하지 않습니다]"}""")
            else respond("""{"acctNo":"0123456789",$OK}""")
        }.accountNumber()

        assertEquals("0123456789", number)
        assertEquals(2, tokens)
    }

    @Test
    fun stopsWhenRenewedTokenIsAlsoRejected() = runTest {
        val error = assertFailsWith<KiwoomException> {
            source { _, _ -> respond("""{"return_code":8005,"return_msg":"Token이 유효하지 않습니다"}""") }.accountNumber()
        }
        assertEquals(8005, error.code)
        assertEquals(2, tokens)
    }

    @Test
    fun retriesOnceWhenRateLimited() = runTest {
        var calls = 0
        val number = source { _, _ ->
            if (++calls == 1) respond("""{"return_code":5,"return_msg":"[1700:허용된 API 요청 개수를 초과하였습니다]"}""")
            else respond("""{"acctNo":"0123456789",$OK}""")
        }.accountNumber()
        assertEquals("0123456789", number)
        assertEquals(2, calls)
    }

    @Test
    fun explainsWrongServerKey() = runTest {
        val error = assertFailsWith<KiwoomException> {
            source { _, _ -> respond("""{"return_code":3,"return_msg":"[8030:투자구분이 다릅니다]"}""") }.accountNumber()
        }
        assertTrue("모의투자용" in error.message!!)
    }

    @Test
    fun credentialsNeverPrintKeys() {
        assertEquals("Credentials(broker=KIWOOM, server=REAL)", Credentials(Server.REAL, "key", "secret").toString())
    }
}
