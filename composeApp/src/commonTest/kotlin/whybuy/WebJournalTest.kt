package whybuy

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate

class WebJournalTest {
    private val trade = Trade(
        Market.KR, "20261222", "1", "005930", "삼성전자", TradeSide.BUY, "매수",
        quantity = 20.0, price = 79_800.0, amount = 1_596_000.0, cost = null,
    )

    /** whybuy-web의 draft.test.ts가 같은 주소를 읽는다. */
    @Test
    fun buildsLinkTheWebCanRead() = assertEquals(
        "https://example.test/import#market=KR&symbol=005930&stockName=%EC%82%BC%EC%84%B1%EC%A0%84%EC%9E%90" +
            "&tradedOn=2026-12-22&price=79800&quantity=20&thesis=A%26B%20%2B%20100%25%0A%EB%91%98%EC%A7%B8%20%EC%A4%84",
        journalLink("https://example.test", trade, " A&B + 100%\n둘째 줄\n"),
    )

    /** whybuy-web의 draft.test.ts가 같은 주소를 읽는다. */
    @Test
    fun marksSales() = assertEquals(
        "/import#side=sell&market=KR&symbol=005930&stockName=a&tradedOn=2026-12-22&price=79800&quantity=20",
        journalLink("", trade.copy(name = "a", side = TradeSide.SELL), ""),
    )

    @Test
    fun keepsDecimalsAndKnownCost() {
        val link = journalLink("", trade.copy(market = Market.US, quantity = 0.123456, price = 226.3, cost = 0.0), "")
        assertTrue("price=226.3&quantity=0.123456&fee=0" in link, link)
        assertFalse("thesis" in link)
    }

    @Test
    fun keepsCoinDecimals() {
        val coin = trade.copy(market = Market.CRYPTO, symbol = "BTC", name = "비트코인")
        val small = journalLink("", coin.copy(quantity = 0.00012345, price = 131_200_000.0, cost = 8.0983), "")
        assertTrue("market=CRYPTO&symbol=BTC&" in small, small)
        assertTrue("price=131200000&quantity=0.00012345&fee=8.0983" in small, small)
        val cheap = journalLink("", coin.copy(quantity = 500_000_000_000.0, price = 0.00051234), "")
        assertTrue("price=0.00051234&quantity=500000000000" in cheap, cheap)
    }

    private fun TestScope.state() = AppState(
        this, SessionCredentialStore(),
        object : MemoStore {
            override fun load() = emptyList<Memo>()
            override fun save(memos: List<Memo>) = Unit
        },
        { SampleAccountSource(LocalDate(2026, 12, 26)) }, { LocalDate(2026, 12, 26) },
    )

    private fun connected(server: Server, check: (AppState) -> Unit) = runTest {
        val state = state()
        state.connect(Credentials(server, "key", "secret"))
        advanceUntilIdle()
        check(state)
    }

    @Test
    fun offersLinkOnlyForRealTrades() {
        connected(Server.REAL) { state ->
            val trades = state.trades.getValue(Market.KR).valueOrNull!!.trades
            val sell = trades.first { it.side == TradeSide.SELL }
            assertTrue(state.journalLink(state.target(trades.first()))!!.startsWith("$WEB_URL/import#"))
            // 매도에 적은 이유는 웹에 넣을 칸이 없어 보내지 않는다.
            state.editMemo(state.target(sell), "memo")
            val saleLink = state.journalLink(state.target(sell))!!
            assertTrue(saleLink.startsWith("$WEB_URL/import#side=sell&"), saleLink)
            assertFalse("thesis" in saleLink)
            assertNull(state.journalLink(state.target(sell.copy(side = TradeSide.OTHER))))
            assertNull(state.journalLink(state.target(trades.first().copy(price = 0.0))))
            assertNull(state.journalLink(state.target(state.domestic.valueOrNull!!.holdings.first())))
        }
        connected(Server.MOCK) { state ->
            assertNull(state.journalLink(state.target(state.trades.getValue(Market.KR).valueOrNull!!.trades.first())))
        }
    }

    @Test
    fun usesStockReasonWhenTradeHasNone() = connected(Server.REAL) { state ->
        val holding = state.domestic.valueOrNull!!.holdings.first()
        val target = state.target(state.trades.getValue(Market.KR).valueOrNull!!.trades.first())
        state.editMemo(state.target(holding), "stock")
        assertTrue(state.journalLink(target)!!.endsWith("&thesis=stock"))
        state.editMemo(target, "trade")
        assertTrue(state.journalLink(target)!!.endsWith("&thesis=trade"))
    }
}
