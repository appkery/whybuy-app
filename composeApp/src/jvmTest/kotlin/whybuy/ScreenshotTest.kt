package whybuy

import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDate
import whybuy.ui.ProductDraft
import whybuy.ui.fillProducts

/** 화면을 그려 macOS의 글자 인식까지 거친다. 실제 은행 화면이 아니라 흔한 배치를 흉내 낸 것이다. */
class ScreenshotTest {
    private val mac = System.getProperty("os.name").startsWith("Mac")
    private val deposit = FoundProduct("우리은행 정기예금 1년", 10_000_000, 10_240_000)
    private val fund = FoundProduct("미래에셋 TDF 2045", 6_000_000, 5_870_000)

    private class Page(height: Int) {
        val image = BufferedImage(1170, height, BufferedImage.TYPE_INT_RGB)
        private val canvas = image.createGraphics().apply {
            setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            color = Color.WHITE
            fillRect(0, 0, 1170, height)
        }
        fun left(text: String, x: Int, y: Int, size: Int = 44) {
            canvas.color = Color(0x22, 0x22, 0x22)
            canvas.font = Font("Apple SD Gothic Neo", Font.PLAIN, size)
            canvas.drawString(text, x, y)
        }
        fun right(text: String, x: Int, y: Int, size: Int = 44) {
            canvas.font = Font("Apple SD Gothic Neo", Font.PLAIN, size)
            left(text, x - canvas.fontMetrics.stringWidth(text), y, size)
        }
    }

    private fun read(name: String, height: Int = 2532, draw: Page.() -> Unit): List<TextBox> {
        val page = Page(height).apply(draw)
        val bytes = ByteArrayOutputStream().also { ImageIO.write(page.image, "png", it) }.toByteArray()
        File("build/screens").apply { mkdirs() }.resolve("ocr-$name.png").writeBytes(bytes)
        return MacScreenshotReader.recognize(bytes)
    }

    @Test
    fun readsLabelledCards() {
        if (!mac) return
        val boxes = read("cards") {
            left("9:41", 80, 80)
            left("개인형 IRP", 60, 220, 56)
            left("총 평가금액", 60, 330); right("16,110,000원", 1110, 330, 56)
            left("2026.12.24 기준", 60, 400, 34)
            listOf(
                listOf(deposit.name, "10,000,000원", "10,240,000원", "+240,000원", "+2.40%"),
                listOf(fund.name, "6,000,000원", "5,870,000원", "-130,000원", "-2.17%"),
            ).forEachIndexed { i, (name, invested, value, profit, rate) ->
                val y = 600 + i * 600
                left(name, 60, y, 50)
                left("원리금보장형", 60, y + 70, 34)
                left("매입금액", 60, y + 170); right(invested, 1110, y + 170)
                left("평가금액", 60, y + 250); right(value, 1110, y + 250)
                left("평가손익", 60, y + 330); right(profit, 1110, y + 330)
                left("수익률", 60, y + 410); right(rate, 1110, y + 410)
            }
            left("홈", 100, 2450); left("메뉴", 900, 2450)
        }
        assertEquals(PensionScreenshot(listOf(deposit, fund), LocalDate(2026, 12, 24)), parsePensionScreenshots(listOf(boxes)))
    }

    @Test
    fun readsTable() {
        if (!mac) return
        val boxes = read("table") {
            left("보유상품", 60, 220, 56)
            left("상품명", 60, 400, 36); right("매입금액", 760, 400, 36); right("평가금액", 1110, 400, 36)
            left(deposit.name, 60, 520, 38); right("10,000,000", 760, 520, 38); right("10,240,000", 1110, 520, 38)
            left(fund.name, 60, 640, 38); right("6,000,000", 760, 640, 38); right("5,870,000", 1110, 640, 38)
            left("합계", 60, 760, 38); right("16,000,000", 760, 760, 38); right("16,110,000", 1110, 760, 38)
        }
        assertEquals(listOf(deposit, fund), parsePensionScreenshots(listOf(boxes)).products)
    }

    @Test
    fun readsValueAndProfitWithoutLabels() {
        if (!mac) return
        // 세로로 길게 이어 붙인 캡처도 읽는다.
        val boxes = read("list", height = 7000) {
            left(deposit.name, 60, 520); right("10,240,000원", 1110, 520)
            right("+240,000원 (2.40%)", 1110, 590, 36)
            left(fund.name, 60, 6700); right("5,870,000원", 1110, 6700)
            right("-130,000원 (-2.17%)", 1110, 6770, 36)
        }
        assertEquals(listOf(deposit, fund), parsePensionScreenshots(listOf(boxes)).products, "읽은 글자: $boxes")
    }

    /** 어느 높이에 있는 줄이든 잘리거나 두 번 나오지 않아야 한다. */
    @Test
    fun readsEveryLineOfLongScreenshot() {
        if (!mac) return
        val amounts = List(45) { "1,${100 + it},000원" }
        val boxes = read("long", height = 7000) {
            amounts.forEachIndexed { i, amount -> left(amount, 60, 150 + i * 150) }
        }
        assertEquals(amounts, boxes.sortedBy { it.middle }.map { it.text.filterNot(Char::isWhitespace) })
    }

    @Test
    fun slicesLongImagesWithOverlap() {
        assertEquals(1, slices(2532.0 / 1170).size)
        for (aspect in listOf(2.5, 4.6, 5.98, 20.0)) {
            val slices = slices(aspect)
            assertEquals(0.0, slices.first().top)
            assertEquals(1.0, slices.last().bottom, 1e-9)
            slices.zipWithNext { a, b -> assertTrue(a.bottom - b.top >= a.overlap - 1e-9) }
        }
    }

    @Test
    fun rejectsBrokenImage() {
        if (!mac) return
        assertFailsWith<IllegalStateException> { MacScreenshotReader.recognize("not an image".encodeToByteArray()) }
    }

    private fun box(text: String, left: Double, top: Double, right: Double) = TextBox(text, left, top, right, top + 0.02)

    @Test
    fun leavesUnknownAmountsEmpty() {
        val name = box("정기예금 1년", 0.05, 0.1, 0.4)
        assertEquals(
            listOf(FoundProduct("정기예금 1년", null, 1_000_000)),
            parsePensionScreenshots(listOf(listOf(name, box("1,000,000원", 0.7, 0.1, 0.95)))).products,
        )
        // 이름표도 수익률도 없으면 어느 쪽이 매입금액인지 정하지 않는다.
        assertEquals(
            listOf(FoundProduct("정기예금 1년", null, null)),
            parsePensionScreenshots(
                listOf(listOf(name, box("1,000,000원", 0.7, 0.1, 0.95), box("1,100,000원", 0.7, 0.15, 0.95))),
            ).products,
        )
        assertEquals(emptyList(), parsePensionScreenshots(listOf(listOf(name))).products)
    }

    @Test
    fun keepsCashButSkipsTotals() {
        val boxes = listOf(
            box("총 자산", 0.05, 0.1, 0.3), box("1,120,000원", 0.7, 0.1, 0.95),
            box("정기예금 1년", 0.05, 0.2, 0.4), box("1,000,000원", 0.7, 0.2, 0.95),
            box("현금성 자산", 0.05, 0.3, 0.4), box("120,000원", 0.7, 0.3, 0.95),
        )
        assertEquals(
            listOf("정기예금 1년", "현금성 자산"), parsePensionScreenshots(listOf(boxes)).products.map { it.name },
        )
    }

    @Test
    fun joinsOverlappingScreenshots() {
        fun card(name: String, top: Double, value: String?) = listOfNotNull(
            box(name, 0.05, top, 0.4),
            box("매입금액 1,000,000원", 0.05, top + 0.05, 0.6),
            value?.let { box("평가금액 $it", 0.05, top + 0.1, 0.6) },
        )
        val first = card("정기예금 A", 0.1, "1,010,000원") + card("정기예금 B", 0.8, null)
        val second = card("정기예금 B", 0.1, "1,020,000원") + card("정기예금 C", 0.5, "1,030,000원")
        assertEquals(
            listOf("A" to 1_010_000L, "B" to 1_020_000L, "C" to 1_030_000L)
                .map { (name, value) -> FoundProduct("정기예금 $name", 1_000_000, value) },
            parsePensionScreenshots(listOf(first, second)).products,
        )
    }

    @Test
    fun keepsProductIdentityWhenFilling() {
        val drafts = listOf(
            ProductDraft("a", "정기예금 1년", "1,000", "1,000"), ProductDraft("b", "현금", "500", "500"), ProductDraft("c"),
        )
        val filled = fillProducts(
            drafts,
            listOf(FoundProduct("정기예금1년", null, 2_000), FoundProduct("정기예금 1년", 10, 20), FoundProduct("TDF 2045", 1, 2)),
        )
        assertEquals(ProductDraft("a", "정기예금 1년", "", "2,000"), filled[0])
        assertEquals(drafts[1], filled[1])
        assertEquals(listOf("정기예금 1년", "TDF 2045"), filled.drop(2).map { it.name })
        assertEquals(4, filled.map { it.id }.toSet().size)
    }
}
