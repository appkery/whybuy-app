package whybuy

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import whybuy.ui.ProductDraft
import whybuy.ui.defaultAsOf

private class MemoryPensions(var saved: List<PensionAccount> = emptyList(), var broken: Boolean = false) : PensionStore {
    override fun load() = if (broken) error("깨진 파일") else saved
    override fun save(accounts: List<PensionAccount>) { saved = accounts }
}

private class Keys(var saved: List<SavedAccount> = emptyList(), val broken: Boolean = false) : CredentialStore {
    override val persistent = true
    override suspend fun load() = if (broken) error("접근 거부") else saved
    override suspend fun save(accounts: List<SavedAccount>) { saved = accounts }
}

private object NoMemos : MemoStore {
    override fun load() = emptyList<Memo>()
    override fun save(memos: List<Memo>) = Unit
}

class PensionTest {
    private val today = LocalDate(2026, 12, 26)
    private val sample = SampleAccountSource(today)
    private val woori = PensionAccount(
        "우리은행", LocalDate(2026, 12, 1),
        listOf(PensionProduct("a", "정기예금", 1_000_000, 1_050_000), PensionProduct("b", "TDF", 2_000_000, 1_900_000)),
    )
    private val shinhan = PensionAccount("신한은행", today, listOf(PensionProduct("c", "정기예금", 500_000, 500_000)))
    private val key = SavedAccount(Credentials(Server.REAL, "1111", "secret"), "1111")

    private fun TestScope.state(pensions: PensionStore, keys: Keys = Keys()) = AppState(
        this, keys, NoMemos,
        { object : AccountSource by sample { override val markets = listOf(Market.KR, Market.US) } },
        { today }, pensionStore = pensions,
    )

    @Test
    fun addsEditsAndRemoves() = runTest {
        val pensions = MemoryPensions()
        val keys = Keys(listOf(key))
        val state = state(pensions, keys)
        state.start()
        advanceUntilIdle()
        state.savePension(woori)
        advanceUntilIdle()
        val balance = state.pension.valueOrNull!!
        assertEquals(2_950_000.0, balance.value)
        assertEquals(-50_000.0, balance.profit)
        assertNull(state.domestic)
        assertTrue(state.trades.isEmpty())
        val deposit = balance.holdings.first { it.symbol == "a" }
        state.editMemo(state.target(deposit), "안전하게")

        // 은행과 상품 이름을 고쳐도 이유가 이어진다.
        val renamed = woori.copy("우리", products = listOf(woori.products.first().copy(name = "예금 1년", value = 1_100_000)))
        state.startEditing()
        state.savePension(renamed, state.editing)
        advanceUntilIdle()
        assertNull(state.editing)
        assertEquals(listOf(renamed), pensions.saved)
        assertEquals("안전하게", state.memoText(state.target(state.pension.valueOrNull!!.holdings.single()).key))

        state.disconnect()
        advanceUntilIdle()
        assertTrue(pensions.saved.isEmpty())
        assertEquals("1111", state.session?.account)
        assertEquals(listOf(key), keys.saved)
    }

    @Test
    fun rejectsDuplicateInstitution() = runTest {
        val pensions = MemoryPensions(listOf(woori, shinhan))
        val state = state(pensions)
        state.start()
        advanceUntilIdle()
        state.savePension(woori.copy(products = emptyList()))
        advanceUntilIdle()
        assertTrue(state.connectError != null)
        state.startEditing()
        state.savePension(woori.copy(institution = "신한은행"), state.editing)
        advanceUntilIdle()
        assertTrue(state.connectError != null)
        assertEquals(listOf(woori, shinhan), pensions.saved)
    }

    @Test
    fun combinesWithBrokerAccount() = runTest {
        val state = state(MemoryPensions(listOf(woori, shinhan)), Keys(listOf(key)))
        state.start()
        advanceUntilIdle()
        state.showCombined()
        advanceUntilIdle()
        assertEquals(sample.domestic().value, state.domestic.valueOrNull?.value)
        val balance = state.pension.valueOrNull!!
        assertEquals(3_450_000.0, balance.value)
        // 이름이 같은 예금이라도 은행이 다르면 따로 보여준다.
        assertEquals(3, balance.holdings.size)
        assertEquals("우리은행 IRP", balance.holdings.first().accounts.single().shortName)
        assertEquals(setOf(Market.KR, Market.US), state.trades.keys)
    }

    @Test
    fun unreadableFileIsNotOverwritten() = runTest {
        val pensions = MemoryPensions(listOf(woori), broken = true)
        val state = state(pensions, Keys(listOf(key)))
        state.start()
        advanceUntilIdle()
        assertEquals("1111", state.session?.account)
        assertTrue(state.connectError != null)
        state.savePension(shinhan)
        advanceUntilIdle()
        assertEquals(listOf(woori), pensions.saved)
    }

    @Test
    fun opensWithoutKeychain() = runTest {
        val state = state(MemoryPensions(listOf(woori)), Keys(broken = true))
        state.start()
        advanceUntilIdle()
        assertEquals("우리은행", state.session?.account)
        assertEquals("접근 거부", state.connectError)
    }

    @Test
    fun renamingKeepsCheckedDate() {
        val drafts = listOf(ProductDraft("a", "정기예금 1년", "1,000,000", "1,050,000"), ProductDraft("b", "TDF", "2,000,000", "1,900,000"))
        assertEquals(woori.asOf, defaultAsOf(woori, drafts, today))
        assertEquals(today, defaultAsOf(woori, listOf(drafts[0].copy(value = "1,060,000"), drafts[1]), today))
        assertEquals(today, defaultAsOf(woori, drafts.take(1), today))
        assertEquals(today, defaultAsOf(null, drafts, today))
    }

    @Test
    fun parsesInput() {
        assertEquals(1_234_000, parseWon(" 1,234,000원"))
        assertEquals(0, parseWon("0"))
        assertNull(parseWon("-1"))
        assertNull(parseWon(""))
        assertEquals(LocalDate(2026, 1, 31), parseDate("2026.01.31"))
        assertNull(parseDate("2026-02-31"))
    }
}
