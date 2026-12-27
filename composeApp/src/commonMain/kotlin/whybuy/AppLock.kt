package whybuy

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** 이 컴퓨터의 주인인지 운영체제에 확인을 맡긴다. */
interface Authenticator {
    /** 화면에 보여줄 확인 방법. 뒤에 "로"가 붙는다. */
    val method: String
    /** 확인되면 true, 사용자가 취소하면 false. 확인할 수 없는 상태면 예외를 던진다. */
    suspend fun authenticate(reason: String): Boolean
}

interface LockStore {
    fun load(): Boolean
    fun save(enabled: Boolean)
}

/**
 * 자리를 비운 사이 옆 사람이 계좌와 메모를 보지 못하게 화면을 가린다.
 * 화면만 막으며 메모 파일을 암호화하지는 않는다.
 */
class AppLock(
    private val scope: CoroutineScope,
    private val store: LockStore,
    /** 없으면 이 운영체제에서는 잠금을 쓸 수 없다. */
    private val authenticator: Authenticator?,
    /** 가릴 내용이 있는지. 계좌를 처음 연결하려고 키를 찾는 동안에는 잠그지 않는다. */
    private val hasContent: () -> Boolean,
    private val onLock: () -> Unit,
    private val now: () -> Instant = { Clock.System.now() },
) {
    val available get() = authenticator != null
    val method get() = authenticator?.method.orEmpty()
    var enabled by mutableStateOf(authenticator != null && store.load()); private set
    var locked by mutableStateOf(enabled); private set
    /** 운영체제의 확인 창이 떠 있는 상태. */
    var confirming by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set

    private var lastUsed = now()

    fun lock() {
        if (!enabled || locked) return
        error = null
        locked = true
        onLock()
    }

    /** 오래 쓰지 않았으면 잠근다. 컴퓨터가 잠자는 동안에도 흐르는 시계로 잰다. */
    fun lockIfIdle() {
        if (hasContent() && now() - lastUsed >= IDLE_LIMIT) lock()
    }

    /** 키보드나 마우스를 쓸 때마다 부른다. */
    fun used() {
        lockIfIdle()
        lastUsed = now()
    }

    fun unlock() = confirm("계좌와 메모 열기") { locked = false }

    /** 켤 때도 확인한다. 확인할 수 없는 컴퓨터에서 켜면 다시 열 수 없기 때문이다. */
    fun changeEnabled(next: Boolean) = confirm(if (next) "앱 잠금 켜기" else "앱 잠금 끄기") {
        store.save(next)
        enabled = next
        if (!next) locked = false
    }

    private fun confirm(reason: String, onConfirmed: () -> Unit) {
        val authenticator = authenticator ?: return
        if (confirming) return
        confirming = true
        error = null
        scope.launch {
            try {
                if (authenticator.authenticate(reason)) {
                    lastUsed = now()
                    onConfirmed()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "확인하지 못했습니다."
            } finally {
                confirming = false
            }
        }
    }

    companion object {
        val IDLE_LIMIT = 5.minutes
    }
}
