package whybuy

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate

private class Memos(var saved: List<Memo> = emptyList(), val broken: Boolean = false) : MemoStore {
    override fun load() = if (broken) error("깨진 파일") else saved
    override fun save(memos: List<Memo>) { saved = memos }
}

private class Pensions(var saved: List<PensionAccount> = emptyList(), val broken: Boolean = false) : PensionStore {
    override fun load() = if (broken) error("깨진 파일") else saved
    override fun save(accounts: List<PensionAccount>) { saved = accounts }
}

private class Accounts : CredentialStore {
    override val location = "테스트"
    override suspend fun load() = emptyList<SavedAccount>()
    override suspend fun save(accounts: List<SavedAccount>) = Unit
}

class BackupTest {
    private val today = LocalDate(2026, 12, 26)
    private val sample = SampleAccountSource(today)
    private val key = Credentials(Server.REAL, "key", "secret")

    private fun memo(key: String, text: String) = Memo(key, key, "제목", text)
    private fun irp(institution: String, value: Long) =
        PensionAccount(institution, today, listOf(PensionProduct("$institution-1", "정기예금", 1_000, value)))

    private fun TestScope.state(memos: MemoStore, pensions: PensionStore = Pensions()) =
        AppState(this, Accounts(), memos, { sample }, { today }, pensionStore = pensions)

    @Test
    fun movesEverythingToNewComputer() = runTest {
        val old = state(Memos(listOf(memo("a", "이유 A"))), Pensions(listOf(irp("우리은행", 1_100))))
        old.connect(key)
        advanceUntilIdle()
        val holding = old.target(old.domestic.valueOrNull!!.holdings.first())
        old.editMemo(holding, "아직 저장하지 않은 이유")
        val backup = old.createBackup()
        assertEquals(setOf("이유 A", "아직 저장하지 않은 이유"), backup.memos.map { it.text }.toSet())

        val memos = Memos()
        val pensions = Pensions()
        val new = state(memos, pensions)
        new.start()
        advanceUntilIdle()
        assertNull(new.session)
        new.restore(backup, replace = false)
        advanceUntilIdle()
        assertEquals(backup.memos, memos.saved)
        assertEquals(backup.pensions, pensions.saved)
        // 복원한 IRP가 바로 열리고, 이어서 연결한 계좌에도 메모가 나온다.
        assertEquals("우리은행", new.session?.pension?.institution)
        new.connect(key)
        advanceUntilIdle()
        assertEquals("아직 저장하지 않은 이유", new.memoText(holding.key))
        assertFalse(new.compareBackup(backup).let { it.hasNew || it.hasChanged })
    }

    @Test
    fun keepsOrReplacesDifferentContent() = runTest {
        val memos = Memos(listOf(memo("same", "같음"), memo("changed", "지금"), memo("mine", "여기만")))
        val pensions = Pensions(listOf(irp("우리은행", 1_100), irp("신한은행", 1_000)))
        val state = state(memos, pensions)
        state.start()
        advanceUntilIdle()
        assertTrue(state.session!!.combined)
        val backup = Backup(
            today, listOf(memo("same", "같음"), memo("changed", "백업"), memo("new", "새것")), listOf(irp("우리은행", 1_200)),
        )
        val difference = state.compareBackup(backup)
        assertEquals(listOf("new"), difference.newMemos.map { it.key })
        assertEquals(listOf("changed"), difference.changedMemos.map { it.key })
        assertEquals(listOf("우리은행"), difference.changedPensions.map { it.institution })

        state.restore(backup, replace = false)
        assertEquals(listOf("같음", "지금", "여기만", "새것"), memos.saved.map { it.text })
        assertEquals(1_100, pensions.saved.first().products.single().value)

        state.restore(backup, replace = true)
        advanceUntilIdle()
        assertEquals(listOf("같음", "백업", "여기만", "새것"), memos.saved.map { it.text })
        assertEquals("백업", state.memoText("changed"))
        assertEquals(listOf("우리은행" to 1_200L, "신한은행" to 1_000L), pensions.saved.map { it.institution to it.products.single().value })
        // 합쳐 보던 화면에도 바뀐 금액이 나온다.
        assertEquals(2_200.0, state.domestic.valueOrNull?.value)
    }

    @Test
    fun unreadableFilesAreNeitherBackedUpNorOverwritten() = runTest {
        val backup = Backup(today, listOf(memo("a", "이유")), listOf(irp("우리은행", 1_100)))
        val pensions = Pensions()
        val brokenMemos = state(Memos(broken = true), pensions)
        assertFailsWith<IllegalStateException> { brokenMemos.createBackup() }
        assertFailsWith<IllegalStateException> { brokenMemos.restore(backup, replace = true) }
        assertEquals(emptyList(), pensions.saved)
        brokenMemos.connect(key)
        advanceUntilIdle()
        assertFailsWith<IllegalStateException> { brokenMemos.createBackup() }

        val memos = Memos(listOf(memo("b", "있던 이유")))
        val brokenPensions = state(memos, Pensions(broken = true))
        assertFailsWith<IllegalStateException> { brokenPensions.createBackup() }
        assertFailsWith<IllegalStateException> { brokenPensions.restore(backup, replace = true) }
        assertEquals(listOf("있던 이유"), memos.saved.map { it.text })
    }

    @Test
    fun sampleMemosStayOutOfBackup() = runTest {
        val state = state(Memos())
        state.openSample()
        advanceUntilIdle()
        state.editMemo(state.target(state.domestic.valueOrNull!!.holdings.first()), "샘플에 적은 이유")
        assertFailsWith<IllegalStateException> { state.createBackup() }
    }
}
