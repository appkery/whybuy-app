package whybuy

import com.sun.jna.Callback
import com.sun.jna.Function
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import com.sun.jna.NativeLong
import com.sun.jna.Pointer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Touch ID로 확인한다. 쓸 수 없으면 macOS가 Mac 로그인 암호를 묻는다. */
object MacAuthenticator : Authenticator {
    override suspend fun authenticate(reason: String): Boolean = when (val code = evaluate(reason)) {
        SUCCESS -> true
        AUTHENTICATION_FAILED, USER_CANCEL, USER_FALLBACK, SYSTEM_CANCEL, APP_CANCEL -> false
        PASSCODE_NOT_SET -> error("Mac 로그인 암호가 없어 확인할 수 없습니다. 시스템 설정에서 암호를 먼저 만드세요.")
        else -> error("macOS가 본인 확인을 하지 못했습니다. (코드 $code)")
    }

    const val SUCCESS = 0L
    const val NOT_INTERACTIVE = -1004L
    private const val AUTHENTICATION_FAILED = -1L
    private const val USER_CANCEL = -2L
    private const val USER_FALLBACK = -3L
    private const val SYSTEM_CANCEL = -4L
    private const val PASSCODE_NOT_SET = -5L
    private const val APP_CANCEL = -9L

    /** LAPolicyDeviceOwnerAuthentication: Touch ID, Apple Watch, Mac 암호 */
    private const val DEVICE_OWNER = 2L

    private val mutex = Mutex()
    @Volatile private var reply = CompletableDeferred<Long>()

    /** 결과 코드를 돌려준다. [interactive]가 false면 창을 띄우지 않고 [NOT_INTERACTIVE]로 끝난다. */
    internal suspend fun evaluate(reason: String, interactive: Boolean = true): Long =
        // 도중에 그만두면 늦게 온 답이 다음 확인의 답으로 쓰일 수 있어 끝까지 기다린다.
        withContext(Dispatchers.IO + NonCancellable) {
            mutex.withLock {
                reply = CompletableDeferred()
                val type = checkNotNull(objc.getFunction("objc_getClass").invokePointer(arrayOf("LAContext")))
                val context = checkNotNull(send(send(type, "alloc"), "init"))
                val text = core.CFStringCreateWithCharacters(null, reason.toCharArray(), NativeLong(reason.length.toLong()))
                try {
                    if (!interactive) send(context, "setInteractionNotAllowed:", 1.toByte())
                    send(context, "evaluatePolicy:localizedReason:reply:", DEVICE_OWNER, text, block)
                    reply.await()
                } finally {
                    core.CFRelease(text)
                    send(context, "release")
                }
            }
        }

    private val core = Native.load("CoreFoundation", CoreFoundationLibrary::class.java)
    private val objc = NativeLibrary.getInstance("objc")
    private val sendMessage: Function = objc.getFunction("objc_msgSend")

    // LAContext 클래스를 쓰려면 프레임워크가 올라와 있어야 한다.
    @Suppress("unused")
    private val framework = NativeLibrary.getInstance("LocalAuthentication")

    private fun send(target: Pointer?, selector: String, vararg arguments: Any): Pointer? =
        sendMessage.invokePointer(arrayOf(target, selector(selector), *arguments))

    private fun selector(name: String) = objc.getFunction("sel_registerName").invokePointer(arrayOf(name))

    private fun interface Reply : Callback {
        fun invoke(block: Pointer?, success: Byte, error: Pointer?)
    }

    // macOS가 답을 보낸 뒤에도 블록을 읽을 수 있으므로 아래 값들은 앱이 끝날 때까지 놓지 않는다.
    private val onReply = Reply { _, success, error ->
        reply.complete(
            if (success.toInt() != 0) SUCCESS
            else sendMessage.invokeLong(arrayOf(error, selector("code"))),
        )
    }
    private val signature = Memory(32).apply { setString(0, "v24@?0B8@\"NSError\"16") }
    private val descriptor = Memory(24).apply {
        setLong(0, 0)
        setLong(8, BLOCK_SIZE)
        setPointer(16, signature)
    }

    /** Objective-C 블록을 메모리에 직접 만든다. 배치는 Clang의 Block ABI를 따른다. */
    private val block = Memory(BLOCK_SIZE).apply {
        setPointer(0, NativeLibrary.getInstance("System").getGlobalVariableAddress("_NSConcreteGlobalBlock"))
        setInt(8, (1 shl 28) or (1 shl 30)) // BLOCK_IS_GLOBAL | BLOCK_HAS_SIGNATURE
        setInt(12, 0)
        setPointer(16, com.sun.jna.CallbackReference.getFunctionPointer(onReply))
        setPointer(24, descriptor)
    }
    private const val BLOCK_SIZE = 32L
}
