package whybuy

import com.sun.jna.Memory
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer
import com.sun.jna.ptr.PointerByReference
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import kotlin.math.ceil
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
    private val frameworks = listOf("Vision", "AppKit").map(NativeLibrary::getInstance)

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
        try {
            mergeSlices(slices(aspectRatio(data)).map { it to read(handler, requestType, it) })
        } finally {
            ObjC.send(handler, "release")
        }
    }

    private fun read(handler: Pointer?, requestType: Pointer, slice: Slice): List<TextBox> {
        val request = ObjC.send(ObjC.send(requestType, "alloc"), "init")
        try {
            ObjC.send(request, "setRevision:", KOREAN_REVISION)
            ObjC.send(request, "setRecognitionLanguages:", array(string("ko-KR"), string("en-US")))
            // 상품명은 사전에 없는 말이 많아 비슷한 낱말로 고치지 않게 한다.
            ObjC.send(request, "setUsesLanguageCorrection:", 0.toByte())
            // Vision의 좌표는 왼쪽 아래가 0이다. CGRect를 바로 넘기는 방법은 칩마다 달라서 NSValue에 담는다.
            val region = Memory(32).apply { write(0, doubleArrayOf(0.0, 1 - slice.bottom, 1.0, slice.bottom - slice.top), 0, 4) }
            val value = ObjC.send(
                ObjC.type("NSValue"), "valueWithBytes:objCType:", region, "{CGRect={CGPoint=dd}{CGSize=dd}}",
            )
            ObjC.send(request, "setValue:forKey:", value, string("regionOfInterest"))
            val error = PointerByReference()
            check(ObjC.sendBoolean(handler, "performRequests:error:", array(request), error)) {
                "이미지에서 글자를 읽지 못했습니다. ${text(ObjC.send(error.value, "localizedDescription"))}"
            }
            val results = ObjC.send(request, "results")
            return (0 until ObjC.sendLong(results, "count")).mapNotNull { textBox(ObjC.send(results, "objectAtIndex:", it)) }
        } finally {
            ObjC.send(request, "release")
        }
    }

    /** 너비를 1로 본 높이. 크기를 알 수 없으면 나누지 않도록 1로 본다. */
    private fun aspectRatio(data: Pointer?): Double {
        val image = ObjC.send(ObjC.type("NSBitmapImageRep"), "imageRepWithData:", data) ?: return 1.0
        val width = ObjC.sendLong(image, "pixelsWide")
        val height = ObjC.sendLong(image, "pixelsHigh")
        return if (width > 0 && height > 0) height.toDouble() / width else 1.0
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

/** 이미지를 가로로 자른 조각. 높이를 1로 본 비율이고 위가 0이다. */
internal data class Slice(val top: Double, val bottom: Double, val overlap: Double)

/** 이보다 길면 나눈다. 휴대폰 한 화면(약 2.2)은 나누지 않는다. */
private const val SLICE_RATIO = 2.4
private const val OVERLAP_RATIO = 0.2

/** 이어 붙인 긴 캡처를 한 번에 읽으면 줄여서 보느라 금액을 틀린다(macOS 15). [aspect]는 너비를 1로 본 높이다. */
internal fun slices(aspect: Double): List<Slice> {
    if (aspect <= SLICE_RATIO) return listOf(Slice(0.0, 1.0, 0.0))
    val count = ceil((aspect - OVERLAP_RATIO) / (SLICE_RATIO - OVERLAP_RATIO)).toInt()
    val step = (aspect - SLICE_RATIO) / (count - 1)
    return List(count) { Slice(it * step / aspect, minOf(1.0, (it * step + SLICE_RATIO) / aspect), OVERLAP_RATIO / aspect) }
}

/** 조각에서 읽은 글자를 이미지 전체 좌표로 옮긴다. 잘린 줄은 버리고 겹친 곳에서 두 번 읽은 줄은 한 번만 남긴다. */
internal fun mergeSlices(slices: List<Pair<Slice, List<TextBox>>>): List<TextBox> {
    val merged = mutableListOf<TextBox>()
    slices.forEach { (slice, boxes) ->
        val height = slice.bottom - slice.top
        val margin = slice.overlap / 4
        val before = merged.toList()
        merged += boxes.map { it.copy(top = slice.top + it.top * height, bottom = slice.top + it.bottom * height) }.filter { box ->
            val whole = (slice.top <= 0 || box.top >= slice.top + margin) &&
                (slice.bottom >= 1 || box.bottom <= slice.bottom - margin)
            whole && before.none { it.overlapsColumn(box) && box.middle in it.top..it.bottom }
        }
    }
    return merged
}
