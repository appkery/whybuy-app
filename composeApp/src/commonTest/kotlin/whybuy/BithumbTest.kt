package whybuy

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpStatusCode
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import whybuy.bithumb.BithumbAccountSource
import whybuy.bithumb.BithumbClient
import whybuy.bithumb.BithumbException
import whybuy.upbit.hmacSha256
import whybuy.upbit.sha512

/** 필드 이름은 빗썸 API 문서를 따르고, 값은 지어낸 것이다. */
class BithumbTest {
    private val requests = mutableListOf<HttpRequestData>()
    private val today = LocalDate(2026, 12, 26)
    private val key = Credentials(Server.REAL, "access", "secret", Broker.BITHUMB)

    private fun source(handle: MockRequestHandleScope.(path: String, request: HttpRequestData) -> HttpResponseData) =
        BithumbAccountSource(BithumbClient(HttpClient(MockEngine { requests += it; handle(it.url.encodedPath, it) }), key))

    private fun MockRequestHandleScope.markets() = respond(
        """[{"market":"KRW-BTC","korean_name":"비트코인"},{"market":"BTC-ABC","korean_name":"에이비씨"},
        {"market":"KRW-XRP","korean_name":"리플"}]""",
    )

    private fun balance(currency: String, balance: String, locked: String = "0", average: String = "0") =
        """{"currency":"$currency","balance":"$balance","locked":"$locked","avg_buy_price":"$average",
        "avg_buy_price_modified":false,"unit_currency":"KRW"}"""

    @Test
    fun readsBalanceAskingOnlyListedMarkets() = runTest {
        val account = source { path, _ ->
            when (path) {
                "/v1/accounts" -> respond(
                    "[" + listOf(
                        balance("KRW", "1000", "500"), balance("BTC", "0.1", "0.1", "80000000"),
                        balance("ABC", "10"), balance("GONE", "3"), balance("XRP", "0"),
                    ).joinToString(",") + "]",
                )
                "/v1/ticker" -> respond(
                    """[{"market":"KRW-BTC","trade_price":100000000},{"market":"BTC-ABC","trade_price":0.00001}]""",
                )
                else -> markets()
            }
        }.crypto()

        assertEquals(1_500.0 to 1_000.0, account.cash to account.orderable)
        assertEquals(listOf("비트코인", "에이비씨"), account.holdings.map { it.name })
        assertEquals(20_010_000.0, account.value, 0.01)
        assertEquals(4_000_000.0, account.profit, 0.01)
        assertEquals(listOf("GONE"), account.unpriced)
        assertEquals("KRW-BTC,BTC-ABC", requests.single { it.url.encodedPath == "/v1/ticker" }.url.parameters["markets"])
        assertTrue(requests.filter { it.url.encodedPath != "/v1/accounts" }.none { "Authorization" in it.headers })
    }

    private fun order(id: String, market: String, executed: String, funds: String) =
        """{"order_id":"$id","market":"$market","side":"bid","order_type":"limit","price":"2000","state":"cancel",
        "created_at":"2026-12-24T23:50:00+09:00","executed_volume":"$executed","executed_funds":"$funds","paid_fee":"50"}"""

    @Test
    fun readsTradesWithFilledDate() = runTest {
        val source = source { path, request ->
            when (path) {
                "/v2/orders/history" -> {
                    // 2026-12-24 00:00 KST
                    val rows = if (request.url.parameters["start_time"] != "1798038000000") "" else listOf(
                        order("a", "KRW-XRP", "50", "60000"), order("b", "KRW-XRP", "0", "0"),
                        order("c", "BTC-ABC", "10", "0.0001"),
                    ).joinToString(",")
                    respond("""{"data":[$rows],"has_next":false,"next_key":null}""")
                }
                "/v1/order" ->
                    if (request.url.parameters["uuid"] == "a") respond(
                        """{"uuid":"a","trades":[{"created_at":"2026-12-25T00:10:00+09:00"},{"created_at":"2026-12-24T23:50:01+09:00"}]}""",
                    ) else respond("""{"error":{"name":"order_not_found","message":"없음"}}""", HttpStatusCode.NotFound)
                else -> markets()
            }
        }
        val page = source.trades(Market.CRYPTO, LocalDate(2026, 11, 26), today)
        assertEquals(listOf("리플" to "20261225", "에이비씨" to "20261224"), page.trades.map { it.name to it.date })
        val trade = page.trades.first()
        assertEquals(listOf(1_200.0, 60_000.0, 50.0), listOf(trade.price, trade.amount, trade.cost))
        assertEquals(listOf("KRW", "BTC"), page.trades.map { it.currency })
        assertEquals(false, page.truncated)
        val history = requests.filter { it.url.encodedPath == "/v2/orders/history" }
        assertEquals(5, history.size)
        // 마지막 구간은 조회하는 날의 끝(12월 27일 0시)까지다.
        assertEquals("1798297200000", history.first().url.parameters["end_time"])

        source.trades(Market.CRYPTO, LocalDate(2026, 11, 26), today)
        assertEquals(2, requests.count { it.url.encodedPath == "/v1/order" })
    }

    @Test
    fun marksMorePagesAsTruncated() = runTest {
        val page = source { _, _ -> respond("""{"data":[],"has_next":true,"next_key":"k"}""") }
            .trades(Market.CRYPTO, today, today)
        assertTrue(page.truncated)
    }

    @Test
    fun signsWithTimestampAndQueryHash() = runTest {
        source { _, _ -> respond("""{"data":[],"has_next":false,"next_key":null}""") }.trades(Market.CRYPTO, today, today)
        val request = requests.single()
        val (head, body, signature) = request.headers["Authorization"]!!.removePrefix("Bearer ").split('.')
        val base64 = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
        val claims = Json.parseToJsonElement(base64.decode(body).decodeToString()) as JsonObject
        assertTrue("HS256" in base64.decode(head).decodeToString())
        assertEquals("access", claims.text("access_key"))
        assertTrue(Regex("\\d{13}").matches(claims["timestamp"].toString()), "숫자로 된 밀리초여야 한다")
        assertEquals(sha512(request.url.encodedQuery.encodeToByteArray()).toHexString(), claims.text("query_hash"))
        assertEquals(
            base64.encode(hmacSha256("secret".encodeToByteArray(), "$head.$body".encodeToByteArray())), signature,
        )
    }

    @Test
    fun explainsErrorsEvenWithStatus200() = runTest {
        val blocked = assertFailsWith<BithumbException> {
            source { _, _ -> respond("""{"error":{"name":"NotAllowIP"}}""", HttpStatusCode.Unauthorized) }.accountNumber()
        }
        assertTrue("공인 IP" in blocked.message!!)
        val hidden = assertFailsWith<BithumbException> {
            source { _, _ -> respond("""{"error":{"name":404,"message":"Code not found"}}""") }.accountNumber()
        }
        assertEquals("404", hidden.code)
        assertTrue("Code not found" in hidden.message!!)
    }
}
