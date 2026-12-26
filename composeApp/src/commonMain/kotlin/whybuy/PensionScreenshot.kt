package whybuy

import kotlin.math.abs
import kotlinx.datetime.LocalDate

/** 이미지에서 읽은 글자 한 덩어리. 좌표는 이미지 크기를 1로 본 비율이고 왼쪽 위가 0이다. */
data class TextBox(val text: String, val left: Double, val top: Double, val right: Double, val bottom: Double) {
    val height get() = bottom - top
    val middle get() = (top + bottom) / 2
    val center get() = (left + right) / 2
    fun overlapsColumn(other: TextBox) = left < other.right && other.left < right
}

interface ScreenshotReader {
    /** 사용자가 고른 이미지마다 글자를 읽는다. 고르지 않고 닫으면 null이다. */
    suspend fun read(): List<List<TextBox>>?
}

/** 스크린샷에서 찾은 상품. 읽지 못했거나 어느 금액인지 알 수 없으면 null로 둔다. */
data class FoundProduct(val name: String, val invested: Long?, val value: Long?)

data class PensionScreenshot(val products: List<FoundProduct>, val asOf: LocalDate?)

/** 상품명을 비교할 때 쓰는 값. 띄어쓰기와 기호는 읽을 때마다 달라질 수 있어 뺀다. */
fun productNameKey(name: String) = name.filter { it.isLetterOrDigit() }.lowercase()

/** 여러 장을 합친다. 스크롤하며 찍어 겹친 상품은 한 번만 남긴다. */
fun parsePensionScreenshots(images: List<List<TextBox>>): PensionScreenshot {
    val products = mutableListOf<FoundProduct>()
    images.forEach { image ->
        val before = products.toList()
        PensionImageParser(image).products().forEach { found ->
            // 화면 끝에서 잘려 금액 일부가 없는 쪽을 버린다.
            val same = before.firstOrNull {
                productNameKey(it.name) == productNameKey(found.name) &&
                    agrees(it.invested, found.invested) && agrees(it.value, found.value)
            }
            if (same == null) products += found
            else products[products.indexOf(same)] =
                FoundProduct(same.name, same.invested ?: found.invested, same.value ?: found.value)
        }
    }
    // 여러 장의 기준일이 다르면 하나로 정할 수 없다.
    val dates = images.mapNotNull(::findBaseDate).distinct()
    return PensionScreenshot(products, dates.singleOrNull())
}

private fun agrees(a: Long?, b: Long?) = a == null || b == null || a == b

private val baseDate = Regex("""(20\d\d)\s*[.\-/년]\s*(\d{1,2})\s*[.\-/월]\s*(\d{1,2})""")

private fun findBaseDate(image: List<TextBox>): LocalDate? = image.firstNotNullOfOrNull { box ->
    if ("기준" !in box.text || "기준가" in box.text) return@firstNotNullOfOrNull null
    baseDate.find(box.text)?.destructured?.let { (year, month, day) ->
        parseDate("$year-${month.padStart(2, '0')}-${day.padStart(2, '0')}")
    }
}

private enum class Kind { INVESTED, VALUE, PROFIT, OTHER }

private sealed interface Token { val box: TextBox }
private data class Label(val kind: Kind, override val box: TextBox) : Token
private data class Name(override val box: TextBox) : Token
/** 상품이 아닌 구역의 제목. 뒤따르는 금액은 합계로 본다. */
private data class Heading(override val box: TextBox) : Token
private data class Amount(val won: Long, val sign: Int, override val box: TextBox) : Token
private data class Rate(val percent: Double, override val box: TextBox) : Token

/**
 * 금융회사마다 화면이 달라 자리를 정해 두지 않고, 상품명 뒤에 나오는 금액을 이름표로 구분한다.
 * 이름표는 금액의 왼쪽이나 위(표의 열 제목)에 있다고 본다.
 */
private class PensionImageParser(private val image: List<TextBox>) {
    private class Block(var name: String, var nameBox: TextBox) {
        val amounts = mutableListOf<Pair<Kind?, Amount>>()
        var rate: Double? = null
    }

    fun products(): List<FoundProduct> {
        val blocks = mutableListOf<Block>()
        var block: Block? = null
        var headers = mutableListOf<Label>()
        var headersUsed = false
        val underHeaders = mutableListOf<TextBox>()

        for (row in rows()) {
            var label: Label? = null
            fun keepAsHeader() {
                val unused = label ?: return
                if (headersUsed) {
                    headers = mutableListOf()
                    underHeaders.clear()
                    headersUsed = false
                }
                headers += unused
                label = null
            }
            for (token in row.flatMap(::tokens)) when (token) {
                is Label -> { keepAsHeader(); label = token }
                is Heading -> { block = null; underHeaders.clear() }
                is Name -> {
                    val current = block
                    if (current != null && continues(current.nameBox, token.box)) {
                        current.name += " " + token.box.text
                        current.nameBox = token.box
                    } else {
                        block = Block(token.box.text, token.box).also { blocks += it }
                        underHeaders.clear()
                    }
                }
                is Amount, is Rate -> {
                    val beside = label
                    label = null
                    val kind = if (beside != null) beside.kind else {
                        headersUsed = true
                        val index = underHeaders.count { it.overlapsColumn(token.box) }
                        underHeaders += token.box
                        headersOver(headers, token.box).getOrNull(index)?.kind
                    }
                    if (token is Amount) block?.amounts?.add(kind to token)
                    if (token is Rate && block?.rate == null && kind != Kind.INVESTED && kind != Kind.VALUE) {
                        block?.rate = token.percent
                    }
                }
            }
            keepAsHeader()
        }
        val found = blocks.filter { it.amounts.any { (kind, _) -> kind != Kind.OTHER } }.map(::resolve)
        // 계좌 이름 옆에 적힌 합계가 상품처럼 읽힌 경우를 뺀다.
        return found.filterNot { item ->
            val others = found.filter { it !== item }
            item.value != null && item.value > 0 && others.size >= 2 && others.sumOf { it.value ?: 0 } == item.value
        }
    }

    private fun rows(): List<List<TextBox>> {
        val rows = mutableListOf<MutableList<TextBox>>()
        image.sortedBy { it.middle }.forEach { box ->
            val row = rows.lastOrNull()
            if (row != null && abs(row.last().middle - box.middle) < minOf(row.last().height, box.height) / 2) row += box
            else rows += mutableListOf(box)
        }
        return rows.map { row -> row.sortedBy { it.left } }
    }

    /** 긴 상품명이 다음 줄로 이어졌는지. */
    private fun continues(above: TextBox, below: TextBox) =
        abs(above.left - below.left) < 0.02 && below.top - above.bottom < above.height * 0.5 &&
            below.height > above.height * 0.85

    private fun headersOver(headers: List<Label>, box: TextBox): List<Label> =
        headers.filter { it.box.overlapsColumn(box) }.ifEmpty {
            listOfNotNull(headers.minByOrNull { abs(it.box.center - box.center) }
                ?.takeIf { abs(it.box.center - box.center) < 0.12 })
        }

    private fun resolve(block: Block): FoundProduct {
        fun labelled(kind: Kind) = block.amounts.firstOrNull { it.first == kind }?.second
        var invested = labelled(Kind.INVESTED)?.won
        var value = labelled(Kind.VALUE)?.won
        val unknown = block.amounts.filter { it.first == null }.map { it.second }
        val rate = block.rate
        val profit = (labelled(Kind.PROFIT) ?: unknown.firstOrNull { it.sign != 0 })?.let {
            // 화살표나 색으로만 손실을 나타내는 화면에서는 수익률의 부호를 따른다.
            it.won * if (it.sign != 0) it.sign else if (rate != null && rate < 0) -1 else 1
        }
        val plain = unknown.filter { it.sign == 0 }.map { it.won }

        fun matches(value: Long, invested: Long) =
            if (profit != null) value - invested == profit
            else rate != null && invested > 0 && abs((value.toDouble() / invested - 1) * 100 - rate) < 0.02

        if (value == null && invested == null) {
            if (plain.size == 1) value = plain.single()
            else plain.firstNotNullOfOrNull { v -> plain.firstOrNull { v != it && matches(v, it) }?.let { v to it } }
                ?.let { value = it.first; invested = it.second }
        } else if (value == null) {
            val known = invested!!
            value = plain.singleOrNull() ?: plain.firstOrNull { matches(it, known) }
        } else if (invested == null) {
            val known = value
            invested = plain.firstOrNull { matches(known, it) }
        }
        if (profit != null) {
            if (invested == null) invested = value?.minus(profit)
            else if (value == null) value = invested + profit
        }
        return FoundProduct(block.name, invested?.takeIf { it >= 0 }, value?.takeIf { it >= 0 })
    }

    private fun tokens(box: TextBox): List<Token> {
        fun part(range: IntRange, text: String): TextBox {
            val unit = (box.right - box.left) / box.text.length
            return box.copy(text = text, left = box.left + unit * range.first, right = box.left + unit * (range.last + 1))
        }
        val found = mutableListOf<Token>()
        var start = 0
        number.findAll(box.text).forEach { match ->
            words(part(start until match.range.first, box.text.substring(start, match.range.first)), found)
            start = match.range.last + 1
            val sign = when (match.groupValues[1]) { "" -> 0; "+", "▲", "△" -> 1; else -> -1 }
            val place = part(match.range, match.value)
            val percent = match.groupValues[2]
            if (percent.isNotEmpty()) {
                percent.replace(",", ".").toDoubleOrNull()?.let { found += Rate(if (sign < 0) -it else it, place) }
            } else {
                (match.groupValues[3] + match.groupValues[4]).filter { it.isDigit() }.toLongOrNull()
                    ?.let { found += Amount(it, sign, place) }
            }
        }
        words(part(start until box.text.length, box.text.substring(start)), found)
        return found
    }

    private fun words(box: TextBox, into: MutableList<Token>) {
        val text = box.text.trim(' ', ':', '|', '·', '>', '(', '/', ',')
        val compact = text.filterNot { it.isWhitespace() }
        val labels = compact.split('/', '|', '·').map { labelKind(it.replace(unit, "")) }
        when {
            labels.all { it != null } -> labels.forEach { into += Label(it!!, box) }
            compact.count { it.isLetter() } < 2 || noise.matches(compact) -> Unit
            heading.containsMatchIn(compact) -> into += Heading(box)
            else -> into += Name(box.copy(text = text))
        }
    }

    private fun labelKind(text: String) = when {
        investedLabel.matches(text) -> Kind.INVESTED
        valueLabel.matches(text) -> Kind.VALUE
        profitLabel.matches(text) -> Kind.PROFIT
        otherLabel.matches(text) -> Kind.OTHER
        else -> null
    }

    private companion object {
        // 쉼표를 마침표로 읽는 일이 있어 둘 다 받는다. 상품명의 숫자와 헷갈리지 않게 쉼표나 "원"이 있어야 금액이다.
        val number = Regex(
            """([+\-−–▲▼△▽])?\s*(?:(\d+(?:[.,]\d+)?)\s*%|(\d{1,3}(?:[.,]\s?\d{3})+)(?![\d.,]|\s*[좌주%])\s*원?|(?<![\d.,])(\d+)\s*원)""",
        )
        val unit = Regex("""\((원|%|단위:?원)\)?$|\)$""")
        val investedLabel = Regex("(총)?(매입|매수|투자|납입|가입|불입|취득|예치|신규)(금액|원금|금|액|가액)|(투자)?원금")
        val valueLabel = Regex("(현재)?평가(금액|액|잔액|금)|현재(금액|가치|잔액)|보유(금액|잔액)|적립(금|금액)|잔액|잔고")
        val profitLabel = Regex("(평가|투자|누적|운용)?(손익|수익금|수익|이익)(금액|금|액)?")
        val otherLabel = Regex(
            "총.*|.*(금액|원금|이자|수익률|손익률|이율|금리|수수료|비중|좌수|수량|기준가|기준가격|만기일|가입일|매수일|기준일)",
        )
        val noise = Regex(
            "상품명?|종목명?|보유상품|펀드|예금|ETF|채권|현금성|실적배당(형|상품)?|원리금(비)?보장(형|상품)?|" +
                "상세(보기)?|더보기|매수|매도|변경|해지|교체|운용중|(매우)?(높은|낮은|보통)?위험|\\d등급.*|연|세전|세후|" +
                ".*(만기|기준|등급).*",
            RegexOption.IGNORE_CASE,
        )
        val heading = Regex("^(나의|내|총|전체)|합계|님|계좌|현황|조회|내역|(IRP|퇴직연금|(?<!현금성)자산|보유상품목록)$", RegexOption.IGNORE_CASE)
    }
}
