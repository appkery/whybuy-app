package whybuy

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate

private class MemoryMemos(var saved: List<Memo> = emptyList(), val broken: Boolean = false) : MemoStore {
    override fun load() = if (broken) error("깨진 파일") else saved
    override fun save(memos: List<Memo>) { saved = memos }
}

private class MemoryCredentials(
    var saved: List<SavedAccount> = emptyList(),
    var loadError: Exception? = null,
) : CredentialStore {
    override val persistent = true
    override suspend fun load() = loadError?.let { throw it } ?: saved
    override suspend fun save(accounts: List<SavedAccount>) { saved = accounts }
}

class AppStateTest {
    private val today = LocalDate(2026, 12, 26)
    private val sample = SampleAccountSource(today)
    private val key = Credentials(Server.REAL, "key", "secret")

    private fun TestScope.state(
        memos: MemoStore = MemoryMemos(),
        credentials: CredentialStore = MemoryCredentials(),
        source: AccountSource = sample,
    ) = AppState(this, credentials, memos, { source }, { today })

    @Test
    fun keepsDomesticWhenOverseasFails() = runTest {
        val state = state(source = object : AccountSource by sample {
            override suspend fun overseas(): OverseasAccount = error("모의투자에서 지원하지 않는 API 입니다.")
        })
        state.connect(key)
        advanceUntilIdle()
        assertEquals(sample.domestic().holdings, state.domestic.valueOrNull?.holdings)
        assertIs<Load.Failed>(state.overseas)
    }

    @Test
    fun failedConnectionDoesNotSaveKey() = runTest {
        val credentials = MemoryCredentials()
        val state = state(credentials = credentials, source = object : AccountSource by sample {
            override suspend fun accountNumber(): String = error("키 오류")
        })
        state.connect(key)
        advanceUntilIdle()
        assertNull(state.session)
        assertTrue(credentials.saved.isEmpty())
        assertEquals("키 오류", state.connectError)
    }

    @Test
    fun savesMemosAndKeepsThemAfterDisconnect() = runTest {
        val memos = MemoryMemos()
        val credentials = MemoryCredentials()
        val state = state(memos, credentials)
        state.connect(key)
        advanceUntilIdle()
        val holding = state.domestic.valueOrNull!!.holdings.first()
        state.editMemo(state.target(holding), "배당을 보고 샀다")
        state.disconnect() // 자동 저장 대기 중에 연결을 해제해도 남아야 한다.
        advanceUntilIdle()
        assertEquals("배당을 보고 샀다", memos.saved.single().text)
        assertTrue(credentials.saved.isEmpty())
        assertNull(state.session)
    }

    /** 키 이름을 계좌번호로 쓰는 계좌. "bad"로 시작하면 연결에 실패한다. */
    private fun TestScope.accounts(credentials: CredentialStore, memos: MemoStore = MemoryMemos()) =
        AppState(this, credentials, memos, { key ->
            object : AccountSource by sample {
                override suspend fun accountNumber() =
                    if (key.appKey.startsWith("bad")) error("키 오류") else key.appKey
            }
        }, { today })

    private fun key(number: String, secret: String = "secret") = Credentials(Server.REAL, number, secret)
    private fun saved(number: String) = SavedAccount(key(number), number)

    @Test
    fun addsSwitchesAndRemovesAccounts() = runTest {
        val credentials = MemoryCredentials()
        val memos = MemoryMemos()
        val state = accounts(credentials, memos)
        state.start()
        advanceUntilIdle()
        state.connect(key("1111"))
        advanceUntilIdle()
        state.startAdding()
        state.connect(key("2222"))
        advanceUntilIdle()
        assertEquals(false, state.adding)
        assertEquals("2222", state.session?.account)
        assertEquals(listOf(saved("1111"), saved("2222")), credentials.saved)

        val holding = state.domestic.valueOrNull!!.holdings.first()
        val trade = state.trades.getValue(Market.KR).valueOrNull!!.trades.first()
        val tradeKey = state.target(trade).key
        state.editMemo(state.target(holding), "이유")
        state.switchTo(state.accounts.first()) // 자동 저장 대기 중에 계좌를 바꿔도 남아야 한다.
        advanceUntilIdle()
        assertEquals("1111", state.session?.account)
        assertEquals("이유", memos.saved.single().text)
        assertEquals("이유", state.memoText(holding.stockKey))
        assertTrue(tradeKey != state.target(trade).key)

        state.disconnect()
        advanceUntilIdle()
        assertEquals("2222", state.session?.account)
        assertEquals(listOf(saved("2222")), credentials.saved)
    }

    @Test
    fun failedAdditionKeepsCurrentAccount() = runTest {
        val credentials = MemoryCredentials(listOf(saved("1111")))
        val state = accounts(credentials)
        state.start()
        advanceUntilIdle()
        state.startAdding()
        state.connect(key("bad"))
        advanceUntilIdle()
        assertTrue(state.adding)
        assertEquals("키 오류", state.connectError)
        state.cancelAdding()
        assertNull(state.connectError)
        assertEquals("1111", state.session?.account)
        assertEquals(listOf(saved("1111")), credentials.saved)
    }

    @Test
    fun sameAccountOnlyReplacesKey() = runTest {
        val credentials = MemoryCredentials(listOf(saved("1111"), saved("2222")))
        val state = accounts(credentials)
        state.start()
        advanceUntilIdle()
        state.connect(key("1111", "new"))
        advanceUntilIdle()
        assertEquals(listOf(SavedAccount(key("1111", "new"), "1111"), saved("2222")), credentials.saved)
    }

    @Test
    fun sameNumberAtAnotherBrokerIsAnotherAccount() = runTest {
        val credentials = MemoryCredentials(listOf(saved("1111")))
        val state = accounts(credentials)
        state.start()
        advanceUntilIdle()
        val trade = state.trades.getValue(Market.KR).valueOrNull!!.trades.first()
        val kiwoomKey = state.target(trade).key
        // 이미 저장된 거래 메모의 키가 바뀌면 메모를 잃는다.
        assertEquals("trade:${"실전투자:1111".hashCode().toUInt().toString(16)}:${trade.key}", kiwoomKey)
        state.connect(key("1111").copy(broker = Broker.KIS, account = "1111"))
        advanceUntilIdle()
        assertEquals(listOf(Broker.KIWOOM, Broker.KIS), credentials.saved.map { it.credentials.broker })
        assertTrue(state.target(trade).key != kiwoomKey)
    }

    @Test
    fun fillsAccountNumberForKeySavedByOldVersion() = runTest {
        val credentials = MemoryCredentials(listOf(SavedAccount(key("1111"))))
        val state = accounts(credentials)
        state.start()
        advanceUntilIdle()
        assertEquals("1111", state.session?.account)
        assertEquals(listOf(saved("1111")), credentials.saved)
    }

    @Test
    fun deniedKeychainIsNotOverwritten() = runTest {
        val credentials = MemoryCredentials(listOf(saved("1111")), IllegalStateException("접근 거부"))
        val state = accounts(credentials)
        state.start()
        advanceUntilIdle()
        state.connect(key("2222"))
        advanceUntilIdle()
        assertNull(state.session)
        assertEquals(listOf(saved("1111")), credentials.saved)

        credentials.loadError = null
        state.connect(key("2222"))
        advanceUntilIdle()
        assertEquals(listOf(saved("1111"), saved("2222")), credentials.saved)
    }

    @Test
    fun corruptKeychainCanBeReplaced() = runTest {
        val credentials = MemoryCredentials(loadError = CorruptCredentialsException("깨짐"))
        val state = accounts(credentials)
        state.start()
        advanceUntilIdle()
        assertEquals("깨짐", state.connectError)
        state.connect(key("1111"))
        advanceUntilIdle()
        assertEquals(listOf(saved("1111")), credentials.saved)
    }

    @Test
    fun unreadableMemoFileIsNotOverwritten() = runTest {
        val memos = MemoryMemos(saved = listOf(Memo("a", "a", "", "원본")), broken = true)
        val state = state(memos)
        state.connect(key)
        advanceUntilIdle()
        state.editMemo(state.target(state.domestic.valueOrNull!!.holdings.first()), "새 메모")
        advanceUntilIdle()
        assertEquals("원본", memos.saved.single().text)
        assertTrue(state.memoError != null)
    }

    @Test
    fun combinesRealAccounts() = runTest {
        val mock = SavedAccount(key("3333").copy(server = Server.MOCK), "3333")
        val memos = MemoryMemos()
        val state = accounts(MemoryCredentials(listOf(saved("1111"), saved("2222"), mock)), memos)
        state.start()
        advanceUntilIdle()
        assertTrue(state.session!!.combined) // 합칠 계좌가 둘 이상이면 모든 계좌로 시작한다.
        state.switchTo(state.accounts.first())
        advanceUntilIdle()
        val one = state.domestic.valueOrNull!!
        val oneUs = state.overseas.valueOrNull!!
        val firstTrade = state.trades.getValue(Market.KR).valueOrNull!!.trades.first()
        state.editMemo(state.target(firstTrade), "첫 계좌의 이유")

        state.showCombined()
        advanceUntilIdle()
        val both = state.domestic.valueOrNull!!
        assertEquals(one.value * 2, both.value)
        assertEquals(oneUs.cash.single().amount * 2, state.overseas.valueOrNull!!.cash.single().amount)
        assertEquals(one.holdings.size, both.holdings.size)
        val before = one.holdings.first { it.symbol == "005930" }
        val merged = both.holdings.first { it.symbol == "005930" }
        assertEquals(before.quantity * 2, merged.quantity)
        assertEquals(before.averagePrice, merged.averagePrice, 0.001)
        assertEquals(before.profitRate, merged.profitRate, 0.001)
        assertEquals(listOf("1111", "2222"), merged.accounts.map { it.account })

        // 합쳐 봐도 거래 메모는 원래 계좌에 붙어 있어야 한다.
        val same = state.trades.getValue(Market.KR).valueOrNull!!.trades.filter { it.key == firstTrade.key }
        assertEquals(listOf("첫 계좌의 이유", ""), same.map { state.memoText(state.target(it).key) })
        assertTrue(state.journalLink(state.target(same.first())) != null)

        state.disconnect() // 합친 화면에서는 아무 계좌도 지우지 않는다.
        advanceUntilIdle()
        assertEquals(3, state.accounts.size)
    }

    @Test
    fun returnsToCombinedAfterDisconnect() = runTest {
        val state = accounts(MemoryCredentials(listOf(saved("1111"), saved("2222"), saved("3333"))))
        state.start()
        advanceUntilIdle()
        state.switchTo(state.accounts.first())
        state.disconnect()
        advanceUntilIdle()
        assertEquals(listOf("2222", "3333"), state.session?.members?.map { it.account })
    }

    @Test
    fun keepsCollapsedMarketsAcrossAccounts() = runTest {
        val state = accounts(MemoryCredentials(listOf(saved("1111"), saved("2222"))))
        state.start()
        advanceUntilIdle()
        state.toggle(Market.US, empty = false)
        state.switchTo(state.accounts.first())
        advanceUntilIdle()
        assertTrue(state.isCollapsed(Market.US, empty = false))
        assertFalse(state.isCollapsed(Market.KR, empty = false))
        state.toggle(Market.US, empty = false)
        assertFalse(state.isCollapsed(Market.US, empty = false))
    }

    @Test
    fun collapsesEmptyMarketsUntilOpened() = runTest {
        val state = state()
        assertTrue(state.isCollapsed(Market.US, empty = true))
        state.toggle(Market.US, empty = true)
        assertFalse(state.isCollapsed(Market.US, empty = true))
        // 다시 접으면 기본 상태로 돌아가, 종목이 생겼을 때 펼쳐진다.
        state.toggle(Market.US, empty = true)
        assertTrue(state.isCollapsed(Market.US, empty = true))
        assertFalse(state.isCollapsed(Market.US, empty = false))
    }

    @Test
    fun cyclesSortDirection() = runTest {
        val state = state()
        state.sortBy(HoldingColumn.VALUE)
        assertEquals(HoldingSort(HoldingColumn.VALUE, descending = true), state.sort)
        state.sortBy(HoldingColumn.VALUE)
        assertEquals(HoldingSort(HoldingColumn.VALUE, descending = false), state.sort)
        state.sortBy(HoldingColumn.NAME)
        assertEquals(HoldingSort(HoldingColumn.NAME, descending = false), state.sort)
        state.sortBy(HoldingColumn.NAME)
        state.sortBy(HoldingColumn.NAME)
        assertNull(state.sort)
    }

    @Test
    fun keepsUnknownRateLast() {
        fun coin(name: String, average: Double, rate: Double) =
            Holding(Market.CRYPTO, name, name, 1.0, average, 1.0, 1.0, 0.0, rate, 1.0)
        val coins = listOf(coin("모름", 0.0, 0.0), coin("손실", 1.0, -5.0), coin("수익", 1.0, 5.0))
        fun names(descending: Boolean) = HoldingSort(HoldingColumn.RATE, descending).apply(coins).map { it.name }
        assertEquals(listOf("수익", "손실", "모름"), names(descending = true))
        assertEquals(listOf("손실", "수익", "모름"), names(descending = false))
    }

    @Test
    fun weighsAveragePriceByQuantity() = runTest {
        fun member(number: String, quantity: Double, average: Double) = Session(
            "실전투자", number,
            object : AccountSource by sample {
                override suspend fun domestic() = sample.domestic().copy(
                    holdings = listOf(
                        Holding(
                            Market.KR, "005930", "삼성전자", quantity, average, 200.0,
                            200 * quantity, (200 - average) * quantity, 0.0, 200 * quantity,
                        ),
                    ),
                )
            },
            key(number),
        )
        val source = CombinedAccountSource(listOf(member("1", 1.0, 100.0), member("2", 3.0, 180.0)))
        val merged = source.domestic().holdings.single()
        assertEquals(160.0, merged.averagePrice)
        assertEquals(25.0, merged.profitRate)
    }

    @Test
    fun combinedViewReportsFailedAccount() = runTest {
        var failing = setOf("2222")
        val state = AppState(this, MemoryCredentials(listOf(saved("1111"), saved("2222"))), MemoryMemos(), { key ->
            object : AccountSource by sample {
                override suspend fun domestic() =
                    if (key.appKey in failing) error("점검 중") else sample.domestic()
            }
        }, { today })
        state.start()
        advanceUntilIdle()
        state.showCombined()
        advanceUntilIdle()
        assertEquals(sample.domestic().value, state.domestic.valueOrNull?.value)
        assertEquals(listOf("키움증권 2222: 점검 중"), state.domestic.valueOrNull?.missing)

        failing = setOf("1111", "2222")
        state.refresh()
        advanceUntilIdle()
        assertIs<Load.Failed>(state.domestic)
    }

    @Test
    fun formatsNumbers() {
        assertEquals("-1,234,567원", formatMoney(-1_234_567.0, "KRW"))
        assertEquals("+$1,082.60", formatSignedMoney(1082.6, "USD"))
        assertEquals("-$0.05", formatMoney(-0.05, "USD"))
        assertEquals("0.00%", formatRate(-0.001))
        assertEquals("0.125", formatQuantity(0.125))
        assertEquals("1,200", formatQuantity(1200.0))
        assertEquals("2026.05.11", formatDate("20260511"))
    }
}
