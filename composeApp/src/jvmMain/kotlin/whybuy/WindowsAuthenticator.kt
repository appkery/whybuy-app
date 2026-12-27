package whybuy

import com.sun.jna.Function
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.Guid.GUID
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import java.awt.Frame
import java.awt.Window
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Windows Hello(얼굴, 지문, PIN)로 확인한다. */
object WindowsAuthenticator : Authenticator {
    override val method = "Windows Hello"

    override suspend fun authenticate(reason: String): Boolean = when (val code = evaluate(reason)) {
        VERIFIED -> true
        RETRIES_EXHAUSTED, CANCELED -> false
        DEVICE_NOT_PRESENT, NOT_CONFIGURED ->
            error("Windows Hello가 설정되어 있지 않습니다. Windows 설정의 로그인 옵션에서 PIN을 먼저 만드세요.")
        DISABLED_BY_POLICY -> error("이 PC의 정책이 Windows Hello를 막고 있습니다.")
        DEVICE_BUSY -> error("Windows Hello를 다른 곳에서 쓰고 있습니다. 잠시 뒤 다시 시도하세요.")
        else -> error("Windows가 본인 확인을 하지 못했습니다. (코드 $code)")
    }

    // 사용 가능 여부(UserConsentVerifierAvailability)와 확인 결과(UserConsentVerificationResult)는 0~4의 뜻이 같다.
    private const val VERIFIED = 0
    private const val DEVICE_NOT_PRESENT = 1
    private const val NOT_CONFIGURED = 2
    private const val DISABLED_BY_POLICY = 3
    private const val DEVICE_BUSY = 4
    private const val RETRIES_EXHAUSTED = 5
    private const val CANCELED = 6

    private val mutex = Mutex()

    // 확인 창이 떠 있는 채로 그만두면 창만 남으므로 끝까지 기다린다.
    private suspend fun evaluate(reason: String): Int = withContext(Dispatchers.IO + NonCancellable) {
        mutex.withLock {
            val unavailable = availability()
            if (unavailable != 0) unavailable else verify(reason, appWindow())
        }
    }

    /** 창을 띄우지 않고 Windows Hello를 쓸 수 있는지 묻는다. 0이면 쓸 수 있다. */
    internal fun availability(): Int = winRt {
        factory(STATICS).use { statics ->
            val operation = PointerByReference()
            statics.call(6, operation) // CheckAvailabilityAsync
            Com(operation.value).use(::await)
        }
    }

    private fun verify(reason: String, window: Pointer): Int = winRt {
        factory(INTEROP).use { interop ->
            string(reason) { message ->
                val operation = PointerByReference()
                interop.call(6, window, message, VERIFICATION_OPERATION, operation) // RequestVerificationForWindowAsync
                Com(operation.value).use(::await)
            }
        }
    }

    /** 확인 창은 앱 창 위에 뜬다. 앱을 켤 때 바로 물으면 창이 아직 없을 수 있어 잠시 기다린다. */
    private fun appWindow(): Pointer {
        repeat(50) {
            Window.getWindows().firstOrNull { it is Frame && it.isShowing }?.let { return Native.getWindowPointer(it) }
            Thread.sleep(100)
        }
        error("앱 창을 찾지 못해 본인 확인을 하지 못했습니다.")
    }

    private fun await(operation: Com): Int {
        val info = PointerByReference()
        operation.call(0, ASYNC_INFO, info) // QueryInterface
        Com(info.value).use {
            val status = IntByReference()
            while (true) {
                it.call(7, status) // IAsyncInfo.get_Status
                if (status.value != 0) break
                Thread.sleep(50)
            }
        }
        val result = IntByReference()
        operation.call(8, result) // IAsyncOperation.GetResults. 실패했으면 이 호출이 오류를 돌려준다.
        return result.value
    }

    private fun factory(id: GUID): Com = string("Windows.Security.Credentials.UI.UserConsentVerifier") { name ->
        val factory = PointerByReference()
        check(library.RoGetActivationFactory(name, id, factory))
        Com(factory.value)
    }

    private fun <T> string(text: String, block: (Pointer) -> T): T {
        val string = PointerByReference()
        check(library.WindowsCreateString(text.toCharArray(), text.length, string))
        try {
            return block(string.value)
        } finally {
            library.WindowsDeleteString(string.value)
        }
    }

    /** COM은 스레드마다 준비해야 하므로 [work] 도중에 스레드를 바꾸면 안 된다. */
    private fun <T> winRt(work: () -> T): T {
        val status = library.RoInitialize(1) // RO_INIT_MULTITHREADED
        if (status != RPC_E_CHANGED_MODE) check(status)
        try {
            return work()
        } finally {
            if (status != RPC_E_CHANGED_MODE) library.RoUninitialize()
        }
    }

    private fun check(status: Int) {
        if (status < 0) error("Windows Hello를 쓰지 못했습니다. (코드 ${"0x%08X".format(status)})")
    }

    /** COM 객체. 메서드는 이름이 없고 가상 함수표의 순서로만 부를 수 있다. */
    private class Com(private val pointer: Pointer) : AutoCloseable {
        private fun method(index: Int) =
            Function.getFunction(pointer.getPointer(0).getPointer(index.toLong() * Native.POINTER_SIZE))

        fun call(index: Int, vararg arguments: Any?) = check(method(index).invokeInt(arrayOf(pointer, *arguments)))

        override fun close() {
            method(2).invokeInt(arrayOf(pointer)) // Release
        }
    }

    private const val RPC_E_CHANGED_MODE = 0x80010106.toInt()
    private val STATICS = GUID.fromString("{AF4F3F91-564C-4DDC-B8B5-973447627C65}")
    private val INTEROP = GUID.fromString("{39E050C3-4E74-441A-8DC0-B81104DF949C}")
    private val ASYNC_INFO = GUID.fromString("{00000036-0000-0000-C000-000000000046}")
    /** IAsyncOperation<UserConsentVerificationResult> */
    private val VERIFICATION_OPERATION = GUID.fromString("{FD596FFD-2318-558F-9DBE-D21DF43764A5}")

    private val library = Native.load("combase", CombaseLibrary::class.java)
}

@Suppress("FunctionName")
internal interface CombaseLibrary : Library {
    fun RoInitialize(type: Int): Int
    fun RoUninitialize()
    fun RoGetActivationFactory(name: Pointer, id: GUID, factory: PointerByReference): Int
    fun WindowsCreateString(text: CharArray, length: Int, string: PointerByReference): Int
    fun WindowsDeleteString(string: Pointer): Int
}
