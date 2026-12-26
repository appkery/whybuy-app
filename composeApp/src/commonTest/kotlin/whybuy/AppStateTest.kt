package whybuy

import kotlin.test.Test
import kotlin.test.assertEquals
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

private class MemoryCredentials(var saved: Credentials? = null) : CredentialStore {
    override val persistent = true
    override suspend fun load() = saved
    override suspend fun save(credentials: Credentials) { saved = credentials }
    override suspend fun clear() { saved = null }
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
        assertEquals(3, state.domestic.valueOrNull?.holdings?.size)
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
        assertNull(credentials.saved)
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
        assertNull(credentials.saved)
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
