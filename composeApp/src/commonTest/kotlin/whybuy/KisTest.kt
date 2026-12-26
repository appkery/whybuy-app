package whybuy

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import whybuy.kis.KisAccountSource
import whybuy.kis.KisClient
import whybuy.kis.KisException
import whybuy.kis.KisTokens

private const val OK = """"rt_cd":"0","msg_cd":"KIOK0000","msg1":"정상""""

/** 필드 이름은 공식 저장소(open-trading-api)를 따르고, 값은 지어낸 것이다. */
class KisTest {
    private val requests = mutableListOf<HttpRequestData>()
    private val dataRequests get() = requests.filter { it.headers["tr_id"] != null }
    private val tokens = KisTokens()
    private var issued = 0

    private fun source(
        server: Server = Server.REAL,
        account: String = "1234567801",
        handle: MockRequestHandleScope.(id: String, request: HttpRequestData) -> HttpResponseData,
    ): AccountSource {
        val engine = MockEngine { request ->
            requests += request
            if (request.url.encodedPath == "/oauth2/tokenP") respond("""{"access_token":"t${++issued}","expires_in":86400}""")
            else handle(request.headers["tr_id"]!!, request)
        }
        val credentials = Credentials(server, "key", "secret", Broker.KIS, account)
        return KisAccountSource(KisClient(HttpClient(engine), credentials, tokens))
    }

    @Test
    fun readsDomesticBalance() = runTest {
        val account = source { id, _ ->
            if (id == "TTTC8908R") respond("""{"output":{"ord_psbl_cash":"85341"},$OK}""")
            else respond(
                """{"output1":[
                {"pdno":"005930","prdt_name":"삼성전자","hldg_qty":"3","pchs_avg_pric":"60000.0000","prpr":"59000",
                "evlu_amt":"177000","evlu_pfls_amt":"-3000","evlu_pfls_rt":"-1.67"},
                {"pdno":"035420","prdt_name":"NAVER","hldg_qty":"0"}],
                "output2":[{"dnca_tot_amt":"17534","prvs_rcdl_excc_amt":"-12550","pchs_amt_smtl_amt":"180000",
                "evlu_amt_smtl_amt":"177000","evlu_pfls_smtl_amt":"-3000"}],$OK}""",
            )
        }.domestic()

        assertEquals(listOf(17_534.0, -12_550.0, 85_341.0), listOf(account.deposit, account.depositD2, account.orderable))
        assertEquals(listOf(180_000.0, 177_000.0, -3_000.0), listOf(account.invested, account.value, account.profit))
        assertEquals("005930", account.holdings.single().symbol)
        val request = dataRequests.first()
        assertEquals("openapi.koreainvestment.com", request.url.host)
        assertEquals("12345678", request.url.parameters["CANO"])
        assertEquals("01", request.url.parameters["ACNT_PRDT_CD"])
        assertEquals("Bearer t1", request.headers["authorization"])
        assertEquals("secret", request.headers["appsecret"])
    }

    @Test
    fun readsOverseasBalanceInWon() = runTest {
        val account = source { _, _ ->
            respond(
                """{"output1":[{"pdno":"AAPL","prdt_name":"애플","ccld_qty_smtl1":"2.00000000","avg_unpr3":"200.0000",
                "ovrs_now_pric1":"250.000000","frcr_pchs_amt":"400.00","frcr_evlu_amt2":"500.00","evlu_pfls_amt2":"100.00",
                "evlu_pfls_rt1":"25.00","bass_exrt":"1400.00","buy_crcy_cd":"USD"}],
                "output2":[{"crcy_cd":"USD","frcr_dncl_amt_2":"12.340000"},{"crcy_cd":"KRW","frcr_dncl_amt_2":"5000"}],
                "output3":{},$OK}""",
            )
        }.overseas()

        assertEquals(listOf(ForeignCash("USD", 12.34)), account.cash)
        assertEquals(listOf(560_000.0, 700_000.0, 140_000.0), listOf(account.investedKrw, account.valueKrw, account.profitKrw))
        assertEquals(2.0, account.holdings.single().quantity)
    }

    @Test
    fun mockServerDoesNotPretendOverseasIsEmpty() = runTest {
        assertFailsWith<KisException> { source(Server.MOCK) { _, _ -> respond("{$OK}") }.overseas() }
        assertTrue(requests.isEmpty())
    }

    private fun fill(date: String, number: String) =
        """{"output1":[{"ord_dt":"$date","ord_gno_brno":"00950","odno":"$number","sll_buy_dvsn_cd":"02",
        "sll_buy_dvsn_cd_name":"현금매수","pdno":"005930","prdt_name":"삼성전자","tot_ccld_qty":"2","avg_prvs":"59000",
        "tot_ccld_amt":"118000"}],"ctx_area_fk100":"FK","ctx_area_nk100":"NK",$OK}"""

    @Test
    fun splitsOldTradesAndFollowsContinuation() = runTest {
        val page = source { id, request ->
            when {
                id == "CTSC9215R" -> respond(fill("20260301", "3"))
                request.headers["tr_cont"] == "N" -> respond(fill("20261201", "2"), headers = headersOf("tr_cont", "D"))
                else -> respond(fill("20261202", "1"), headers = headersOf("tr_cont", "M"))
            }
        }.trades(Market.KR, LocalDate(2025, 12, 26), LocalDate(2026, 12, 26))

        assertEquals(listOf("20261202", "20261201", "20260301"), page.trades.map { it.date })
        assertEquals(3, page.trades.distinctBy { it.key }.size)
        assertEquals(TradeSide.BUY, page.trades.first().side)
        assertNull(page.trades.first().cost)
        val (first, second, old) = dataRequests.map { it.url.parameters }
        assertEquals("20260926", first["INQR_STRT_DT"])
        assertEquals("FK" to "NK", second["CTX_AREA_FK100"] to second["CTX_AREA_NK100"])
        assertEquals("20251226" to "20260925", old["INQR_STRT_DT"] to old["INQR_END_DT"])
    }

    @Test
    fun readsOverseasTrades() = runTest {
        val trades = source { _, _ ->
            respond(
                """{"output":[{"ord_dt":"20261210","ord_gno_brno":"01","odno":"7","sll_buy_dvsn_cd":"01","pdno":"KO",
                "prdt_name":"코카콜라","ft_ccld_qty":"3","ft_ccld_unpr3":"61.5","ft_ccld_amt3":"184.5","tr_crcy_cd":"USD"},
                {"ord_dt":"20261211","odno":"8","pdno":"KO","ft_ccld_qty":"0","tr_crcy_cd":"USD"}],$OK}""",
            )
        }.trades(Market.US, LocalDate(2026, 12, 1), LocalDate(2026, 12, 26)).trades

        assertEquals(TradeSide.SELL, trades.single().side)
        assertEquals(184.5, trades.single().amount)
        assertEquals("NASD", dataRequests.single().url.parameters["OVRS_EXCG_CD"])
    }

    @Test
    fun renewsExpiredTokenOnce() = runTest {
        val number = source { _, request ->
            if (request.headers["authorization"] == "Bearer t1") respond(
                """{"rt_cd":"1","msg_cd":"EGW00123","msg1":"기간이 만료된 token 입니다."}""", HttpStatusCode.InternalServerError,
            ) else respond("{$OK}")
        }.accountNumber()
        assertEquals("1234567801", number)
        assertEquals(2, issued)
    }

    @Test
    fun reusesTokenAfterWrongAccountNumber() = runTest {
        val error = assertFailsWith<KisException> {
            source(account = "0000000001") { _, _ ->
                respond("""{"rt_cd":"2","msg_cd":"OPSQ2000","msg1":"ERROR : INPUT INVALID_CHECK_ACNO"}""")
            }.accountNumber()
        }
        assertTrue("INVALID_CHECK_ACNO" in error.message!!)
        source { _, _ -> respond("{$OK}") }.accountNumber()
        assertEquals(1, issued)
    }

    @Test
    fun explainsTokenLimit() = runTest {
        val engine = MockEngine {
            respond("""{"error_code":"EGW00133","error_description":"접근토큰 발급 잠시 후 다시 시도하세요"}""", HttpStatusCode.Forbidden)
        }
        val credentials = Credentials(Server.REAL, "key", "secret", Broker.KIS, "1234567801")
        val error = assertFailsWith<KisException> {
            KisAccountSource(KisClient(HttpClient(engine), credentials, tokens)).accountNumber()
        }
        assertTrue("1분 뒤" in error.message!!)
    }
}
