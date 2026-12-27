package whybuy

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers

class AppLockTest {
    private var saved = false
    private var answer: () -> Boolean = { true }
    private var time = Instant.fromEpochSeconds(0)
    private var content = true
    private var lockCount = 0

    private fun lock(authenticator: Authenticator? = object : Authenticator {
        override val method = "테스트"
        override suspend fun authenticate(reason: String) = answer()
    }) = AppLock(
        CoroutineScope(Dispatchers.Unconfined),
        object : LockStore {
            override fun load() = saved
            override fun save(enabled: Boolean) { saved = enabled }
        },
        authenticator, { content }, { lockCount++ }, { time },
    )

    @Test
    fun staysOpenUntilEnabled() {
        val lock = lock()
        time += 60.minutes
        lock.lockIfIdle()
        lock.lock()
        assertFalse(lock.locked)
    }

    @Test
    fun startsLockedAndOpensOnlyWhenConfirmed() {
        saved = true
        val lock = lock()
        assertTrue(lock.locked)
        answer = { false }
        lock.unlock()
        assertTrue(lock.locked)
        answer = { error("암호 없음") }
        lock.unlock()
        assertTrue(lock.locked)
        assertEquals("암호 없음", lock.error)
        answer = { true }
        lock.unlock()
        assertFalse(lock.locked)
        assertNull(lock.error)
    }

    @Test
    fun changesSettingOnlyWhenConfirmed() {
        val lock = lock()
        answer = { false }
        lock.changeEnabled(true)
        assertFalse(lock.enabled || saved)
        answer = { true }
        lock.changeEnabled(true)
        assertTrue(lock.enabled && saved)
        assertFalse(lock.locked)
        answer = { false }
        lock.changeEnabled(false)
        assertTrue(lock.enabled && saved)
    }

    @Test
    fun locksAfterFiveIdleMinutes() {
        saved = true
        val lock = lock()
        lock.unlock()
        time += 4.minutes
        lock.used()
        time += 4.minutes
        lock.lockIfIdle()
        assertFalse(lock.locked)
        time += 1.minutes
        // 돌아와서 처음 누른 키가 잠금을 미루면 안 된다.
        lock.used()
        assertTrue(lock.locked)
        assertEquals(1, lockCount)
        lock.unlock()
        lock.lockIfIdle()
        assertFalse(lock.locked)
    }

    @Test
    fun doesNotLockWithoutContentOrAuthenticator() {
        saved = true
        content = false
        val lock = lock()
        lock.unlock()
        time += 60.minutes
        lock.lockIfIdle()
        assertFalse(lock.locked)
        assertFalse(lock(authenticator = null).locked)
    }
}
