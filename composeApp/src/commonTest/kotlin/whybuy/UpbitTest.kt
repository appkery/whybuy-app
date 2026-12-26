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
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import whybuy.upbit.UpbitAccountSource
import whybuy.upbit.UpbitClient
import whybuy.upbit.UpbitException
import whybuy.upbit.hmacSha512
import whybuy.upbit.sha512

/** 필드 이름은 업비트 개발자 센터를 따르고, 값은 지어낸 것이다. */
class UpbitTest {
    private val requests = mutableListOf<HttpRequestData>()
    private val today = LocalDate(2026, 12, 26)
    private val key = Credentials(Server.REAL, "access", "secret", Broker.UPBIT)

    private fun source(handle: MockRequestHandleScope.(path: String, request: HttpRequestData) -> HttpResponseData) =
        UpbitAccountSource(UpbitClient(HttpClient(MockEngine { requests += it; handle(it.url.encodedPath, it) }), key))

    private fun MockRequestHandleScope.markets() = respond(
        """[{"market":"KRW-BTC","korean_name":"비트코인"},{"market":"BTC-ABC","korean_name":"에이비씨"},
        {"market":"KRW-XRP","korean_name":"리플"}]""",
    )

    private fun balance(currency: String, balance: String, locked: String = "0", average: String = "0") =
        """{"currency":"$currency","balance":"$balance","locked":"$locked","avg_buy_price":"$average",
        "avg_buy_price_modified":false,"unit_currency":"KRW"}"""

    @Test
    fun readsBalance() = runTest {
        val account = source { path, _ ->
            when (path) {
                "/v1/accounts" -> respond(
                    "[" + listOf(
                        balance("KRW", "1000", "500"), balance("BTC", "0.1", "0.1", "80000000"),
                        balance("ABC", "10"), balance("GONE", "3"), balance("XRP", "0"),
                    ).joinToString(",") + "]",
                )
                "/v1/ticker/all" -> respond(
                    """[{"market":"KRW-BTC","trade_price":1.0E8},{"market":"BTC-ABC","trade_price":0.00001}]""",
                )
                else -> markets()
            }
        }.crypto()

        assertEquals(1_500.0 to 1_000.0, account.cash to account.orderable)
        assertEquals(listOf("비트코인", "에이비씨"), account.holdings.map { it.name })
        assertEquals(16_000_000.0, account.invested, 0.01)
        assertEquals(20_010_000.0, account.value, 0.01)
        // 산 가격을 모르는 코인은 손익에 넣지 않는다.
        assertEquals(4_000_000.0, account.profit, 0.01)
        assertEquals(listOf("GONE"), account.unpriced)
        assertTrue(requests.filter { it.url.encodedPath != "/v1/accounts" }.none { "Authorization" in it.headers })
    }

    private fun order(id: String, market: String, side: String, type: String, executed: String, trades: String = "") =
        """{"uuid":"$id","market":"$market","side":"$side","ord_type":"$type","price":"100000","state":"cancel",
        "created_at":"2026-12-24T23:50:00+09:00","executed_volume":"$executed","paid_fee":"50"$trades}"""

    @Test
    fun readsTradesWithFilledPrice() = runTest {
        val fills = ""","trades":[{"price":"1000","volume":"40","funds":"40000","created_at":"2026-12-24T23:50:01+09:00"},
            {"price":"2000","volume":"10","funds":"20000","created_at":"2026-12-25T00:10:00+09:00"}]"""
        val source = source { path, request ->
            when (path) {
                "/v1/orders/closed" -> respond(
                    if (request.url.parameters["start_time"]!!.startsWith("2026-12-24")) "[" + listOf(
                        order("a", "KRW-XRP", "bid", "price", "50"), order("b", "BTC-ABC", "ask", "limit", "0"),
                    ).joinToString(",") + "]" else "[]",
                )
                "/v1/order" -> respond(order("a", "KRW-XRP", "bid", "price", "50", fills))
                else -> markets()
            }
        }
        val page = source.trades(Market.CRYPTO, LocalDate(2026, 11, 26), today)
        val trade = page.trades.single()
        assertEquals(listOf("XRP", "리플", "20261225"), listOf(trade.symbol, trade.name, trade.date))
        assertEquals(listOf(1_200.0, 60_000.0, 50.0), listOf(trade.price, trade.amount, trade.cost))
        assertEquals(TradeSide.BUY, trade.side)
        assertEquals(false, page.truncated)
        val starts = requests.mapNotNull { it.url.parameters["start_time"] }
        assertEquals(5, starts.size)
        assertEquals("2026-11-26T00:00:00+09:00", starts.last())

        // 이미 읽은 주문의 체결 내역은 다시 묻지 않는다.
        source.trades(Market.CRYPTO, LocalDate(2026, 11, 26), today)
        assertEquals(1, requests.count { it.url.encodedPath == "/v1/order" })
    }

    @Test
    fun signsRawQuery() = runTest {
        source { _, _ -> respond("[]") }.trades(Market.CRYPTO, today, today)
        val request = requests.single()
        val (head, body, signature) = request.headers["Authorization"]!!.removePrefix("Bearer ").split('.')
        val base64 = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
        val claims = Json.parseToJsonElement(base64.decode(body).decodeToString()) as JsonObject
        val raw = "start_time=2026-12-26T00:00:00+09:00&limit=1000&order_by=desc"
        assertEquals("access", claims.text("access_key"))
        assertEquals(sha512(raw.encodeToByteArray()).toHexString(), claims.text("query_hash"))
        assertEquals(
            base64.encode(hmacSha512("secret".encodeToByteArray(), "$head.$body".encodeToByteArray())), signature,
        )
        assertTrue("+" !in request.url.encodedQuery, request.url.encodedQuery)
    }

    @Test
    fun explainsErrorsAndRetriesLimitOnce() = runTest {
        val error = assertFailsWith<UpbitException> {
            source { _, _ ->
                respond(
                    """{"error":{"name":"no_authorization_ip","message":"This is not a verified IP."}}""",
                    HttpStatusCode.Unauthorized,
                )
            }.accountNumber()
        }
        assertTrue("공인 IP" in error.message!!)
        requests.clear()
        source { _, _ ->
            if (requests.size == 1) respond("", HttpStatusCode.TooManyRequests) else respond("[]")
        }.accountNumber()
        assertEquals(2, requests.size)
    }

    private fun state(scope: kotlinx.coroutines.CoroutineScope): AppState {
        val sample = SampleAccountSource(today)
        return AppState(
            scope, SessionStore(),
            object : MemoStore {
                override fun load() = emptyList<Memo>()
                override fun save(memos: List<Memo>) = Unit
            },
            { credentials ->
                val crypto = credentials.broker == Broker.UPBIT
                object : AccountSource by sample {
                    override val markets = if (crypto) listOf(Market.CRYPTO) else listOf(Market.KR, Market.US)
                    override suspend fun accountNumber() = if (crypto) UPBIT_ACCOUNT else credentials.appKey
                    override suspend fun domestic() = if (crypto) error("조회하면 안 됨") else sample.domestic()
                }
            },
            { today },
        )
    }

    private class SessionStore : CredentialStore {
        override val persistent = false
        override suspend fun load() = emptyList<SavedAccount>()
        override suspend fun save(accounts: List<SavedAccount>) = Unit
    }

    @Test
    fun showsOnlyCryptoAndCombinesWithStocks() = runTest {
        val state = state(this)
        state.connect(key)
        advanceUntilIdle()
        assertNull(state.domestic)
        assertEquals(setOf(Market.CRYPTO), state.trades.keys)
        val trade = state.trades.getValue(Market.CRYPTO).valueOrNull!!.trades.first { it.side == TradeSide.BUY }
        assertTrue("market=CRYPTO&" in state.journalLink(state.target(trade)).orEmpty())
        assertNull(state.journalLink(state.target(trade.copy(currency = "BTC"))))
        val memoKey = state.target(trade).key

        // 키를 새로 발급받아도 같은 계좌로 보고 거래 메모를 잇는다.
        state.connect(key.copy(appKey = "renewed"))
        advanceUntilIdle()
        assertEquals(1, state.accounts.size)
        assertEquals(memoKey, state.target(trade).key)

        state.connect(Credentials(Server.REAL, "1234567811", "secret"))
        advanceUntilIdle()
        state.showCombined()
        advanceUntilIdle()
        assertEquals(listOf(Market.KR, Market.US, Market.CRYPTO), state.trades.keys.toList())
        assertEquals(emptyList(), state.domestic.valueOrNull?.missing)
        assertEquals(2, state.crypto.valueOrNull?.holdings?.size)
    }

    @Test
    fun formatsCoins() {
        assertEquals("131,200,000원", formatPrice(131_200_000.0, Market.CRYPTO))
        assertEquals("0.01234원", formatPrice(0.01234, Market.CRYPTO))
        assertEquals("0.00001 BTC", formatPrice(0.00001, Market.CRYPTO, "BTC"))
        assertEquals("0.00012345", formatQuantity(0.00012345))
        assertEquals("500,000,000,000.5", formatQuantity(500_000_000_000.5))
        assertEquals("79,800원", formatPrice(79_800.0, Market.KR))
    }
}
