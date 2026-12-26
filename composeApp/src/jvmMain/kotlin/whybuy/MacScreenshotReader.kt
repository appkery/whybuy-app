package whybuy

import com.sun.jna.Memory
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer
import com.sun.jna.ptr.PointerByReference
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

fun defaultScreenshotReader(): ScreenshotReader? =
    if (System.getProperty("os.name").startsWith("Mac")) MacScreenshotReader else null

/** macOS에 들어 있는 글자 인식(Vision)을 쓴다. 이미지를 밖으로 보내지 않는다. */
object MacScreenshotReader : ScreenshotReader {
    private val extensions = setOf("png", "jpg", "jpeg", "heic", "webp", "tiff")

    override suspend fun read(): List<List<TextBox>>? {
        val files = withContext(Dispatchers.Main) { chooseFiles() }
        if (files.isEmpty()) return null
        return withContext(Dispatchers.IO) { files.map { recognize(it.readBytes()) } }
    }

    private fun chooseFiles(): List<File> {
        val dialog = FileDialog(null as Frame?, "IRP 스크린샷 고르기", FileDialog.LOAD)
        dialog.isMultipleMode = true
        dialog.setFilenameFilter { _, name -> name.substringAfterLast('.').lowercase() in extensions }
        dialog.isVisible = true
        return dialog.files.sortedBy { it.name }.also { dialog.dispose() }
    }

    /** 한국어를 읽는 버전(VNRecognizeTextRequestRevision3)은 macOS 13부터 있다. */
    private const val KOREAN_REVISION = 3L

    @Suppress("unused")
    private val framework = NativeLibrary.getInstance("Vision")

    internal fun recognize(image: ByteArray): List<TextBox> = ObjC.autoreleased {
        require(image.isNotEmpty()) { "빈 이미지입니다." }
        val requestType = ObjC.type("VNRecognizeTextRequest")
        check(ObjC.sendBoolean(ObjC.send(requestType, "supportedRevisions"), "containsIndex:", KOREAN_REVISION)) {
            "스크린샷 읽기는 macOS 13부터 쓸 수 있습니다."
        }
        val bytes = Memory(image.size.toLong()).apply { write(0, image, 0, image.size) }
        val data = ObjC.send(ObjC.type("NSData"), "dataWithBytes:length:", bytes, image.size.toLong())
        val handler = ObjC.send(
            ObjC.send(ObjC.type("VNImageRequestHandler"), "alloc"), "initWithData:options:",
            data, ObjC.send(ObjC.type("NSDictionary"), "dictionary"),
        )
        val request = ObjC.send(ObjC.send(requestType, "alloc"), "init")
        try {
            ObjC.send(request, "setRevision:", KOREAN_REVISION)
            ObjC.send(request, "setRecognitionLanguages:", array(string("ko-KR"), string("en-US")))
            // 상품명은 사전에 없는 말이 많아 비슷한 낱말로 고치지 않게 한다.
            ObjC.send(request, "setUsesLanguageCorrection:", 0.toByte())
            val error = PointerByReference()
            check(ObjC.sendBoolean(handler, "performRequests:error:", array(request), error)) {
                "이미지에서 글자를 읽지 못했습니다. ${text(ObjC.send(error.value, "localizedDescription"))}"
            }
            val results = ObjC.send(request, "results")
            (0 until ObjC.sendLong(results, "count")).mapNotNull { textBox(ObjC.send(results, "objectAtIndex:", it)) }
        } finally {
            ObjC.send(request, "release")
            ObjC.send(handler, "release")
        }
    }

    private fun textBox(observation: Pointer?): TextBox? {
        val candidate = ObjC.send(ObjC.send(observation, "topCandidates:", 1L), "firstObject") ?: return null
        // CGRect를 바로 돌려받는 방법은 칩마다 달라서 NSValue로 받아 복사한다.
        val rect = Memory(32)
        ObjC.send(ObjC.send(observation, "valueForKey:", string("boundingBox")), "getValue:size:", rect, 32L)
        val (x, y, width, height) = rect.getDoubleArray(0, 4)
        return TextBox(text(ObjC.send(candidate, "string")), x, 1 - y - height, x + width, 1 - y)
    }

    private fun array(vararg items: Pointer?) =
        ObjC.send(ObjC.type("NSMutableArray"), "array").also { array -> items.forEach { ObjC.send(array, "addObject:", it) } }

    private fun string(ascii: String) = ObjC.send(ObjC.type("NSString"), "stringWithUTF8String:", ascii)

    private fun text(string: Pointer?) = ObjC.send(string, "UTF8String")?.getString(0, "UTF-8").orEmpty()
}
