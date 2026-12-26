package whybuy

import com.sun.jna.Function
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer

/** JNA로 Objective-C 메서드를 부른다. */
internal object ObjC {
    private val library = NativeLibrary.getInstance("objc")
    val sendMessage: Function = library.getFunction("objc_msgSend")

    fun type(name: String): Pointer =
        checkNotNull(library.getFunction("objc_getClass").invokePointer(arrayOf(name))) { "macOS에 $name 기능이 없습니다." }

    fun selector(name: String): Pointer = library.getFunction("sel_registerName").invokePointer(arrayOf(name))

    fun send(target: Pointer?, selector: String, vararg arguments: Any?): Pointer? =
        sendMessage.invokePointer(arrayOf(target, selector(selector), *arguments))

    fun sendLong(target: Pointer?, selector: String, vararg arguments: Any?): Long =
        sendMessage.invokeLong(arrayOf(target, selector(selector), *arguments))

    /** BOOL은 아래 1바이트만 뜻이 있다. */
    fun sendBoolean(target: Pointer?, selector: String, vararg arguments: Any?): Boolean =
        sendLong(target, selector, *arguments).toByte().toInt() != 0

    /** [work] 동안 macOS가 만든 임시 객체를 끝나면 놓는다. 도중에 스레드를 바꾸면 안 된다. */
    fun <T> autoreleased(work: () -> T): T {
        val pool = library.getFunction("objc_autoreleasePoolPush").invokePointer(emptyArray())
        try {
            return work()
        } finally {
            library.getFunction("objc_autoreleasePoolPop").invokeVoid(arrayOf(pool))
        }
    }
}
