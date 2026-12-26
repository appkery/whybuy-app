package whybuy.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import whybuy.AppState
import whybuy.FoundProduct
import whybuy.Market
import whybuy.PensionAccount
import whybuy.PensionProduct
import whybuy.PensionScreenshot
import whybuy.ScreenshotReader
import whybuy.Session
import whybuy.formatNumber
import whybuy.guessMarket
import whybuy.newPensionProductId
import whybuy.parseDate
import whybuy.parsePensionScreenshots
import whybuy.parseWon
import whybuy.productNameKey

@Composable
fun PensionEditScreen(state: AppState, session: Session) =
    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 440.dp).padding(vertical = 56.dp, horizontal = 24.dp)) {
            Text("${session.shortName} 수정", style = ThesisType.title)
            Text(
                "은행 이름과 상품, 금액을 고칠 수 있습니다. 금액을 고치면 기준일이 오늘로 바뀝니다.",
                Modifier.padding(top = 12.dp, bottom = 16.dp),
                color = Palette.muted,
            )
            PensionForm(state, session, "취소", state::cancelEditing)
        }
    }

internal data class ProductDraft(
    val id: String = newPensionProductId(),
    val name: String = "",
    val invested: String = "",
    val value: String = "",
    /** 직접 고른 시장. null이면 이름으로 짐작한다. */
    val market: Market? = null,
) {
    fun toProduct(): PensionProduct? {
        return PensionProduct(
            id, name.trim().ifEmpty { return null }, parseWon(invested) ?: return null, parseWon(value) ?: return null,
            market,
        )
    }
}

/**
 * 스크린샷에서 찾은 상품을 적던 내용에 채운다. 이름이 같은 상품은 [ProductDraft.id]를 지켜 적어 둔 이유가 이어지게 한다.
 * 읽지 못한 금액은 옛 금액이 새 금액처럼 보이지 않도록 비워 둔다.
 */
internal fun fillProducts(drafts: List<ProductDraft>, found: List<FoundProduct>): List<ProductDraft> {
    val filled = drafts.filterNot { it.name.isBlank() && it.invested.isBlank() && it.value.isBlank() }.toMutableList()
    val used = mutableSetOf<String>()
    found.forEach { product ->
        val invested = product.invested?.let { formatNumber(it.toDouble()) }.orEmpty()
        val value = product.value?.let { formatNumber(it.toDouble()) }.orEmpty()
        val index = filled.indexOfFirst { it.id !in used && productNameKey(it.name) == productNameKey(product.name) }
        val draft = if (index >= 0) filled[index].copy(invested = invested, value = value)
        else ProductDraft(name = product.name, invested = invested, value = value)
        used += draft.id
        if (index >= 0) filled[index] = draft else filled += draft
    }
    return filled
}

/** 기준일을 직접 적지 않았을 때 쓸 날짜. 이름만 고쳤으면 금액을 확인한 날이 그대로 남는다. */
internal fun defaultAsOf(original: PensionAccount?, drafts: List<ProductDraft>, today: LocalDate): LocalDate {
    if (original == null) return today
    val saved = original.products.map { Triple(it.id, it.invested, it.value) }
    val current = drafts.map { Triple(it.id, parseWon(it.invested), parseWon(it.value)) }
    return if (current == saved) original.asOf else today
}

@Composable
private fun ScreenshotImport(reader: ScreenshotReader, onRead: (PensionScreenshot) -> String) {
    val scope = rememberCoroutineScope()
    var reading by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }

    OutlineButton(
        if (reading) "읽는 중…" else "스크린샷에서 채우기",
        onClick = {
            reading = true
            scope.launch {
                try {
                    reader.read()?.let {
                        val result = parsePensionScreenshots(it)
                        failed = result.products.isEmpty()
                        message = if (failed) "상품과 금액을 찾지 못했습니다. 상품별 금액이 보이는 화면인지 확인하거나 직접 적으세요."
                        else onRead(result)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed = true
                    message = e.message ?: "스크린샷을 읽지 못했습니다."
                } finally {
                    reading = false
                }
            }
        },
        Modifier.fillMaxWidth(),
        enabled = !reading,
    )
    Text(
        message ?: "은행 앱의 보유 상품 화면을 고르세요. 여러 장도 됩니다. 이미지는 이 컴퓨터에서만 읽고 저장하지 않습니다.",
        color = if (failed) MaterialTheme.colorScheme.error else Palette.muted,
        style = MaterialTheme.typography.bodySmall,
    )
}

/** IRP를 직접 적는 칸. [original]이 있으면 그 IRP를 고친다. */
@Composable
fun PensionForm(state: AppState, original: Session?, cancelLabel: String, onCancel: () -> Unit) {
    var institution by remember { mutableStateOf(original?.pension?.institution.orEmpty()) }
    var typedAsOf by remember { mutableStateOf<String?>(null) }
    val products = remember {
        val saved = original?.pension?.products.orEmpty().map {
            ProductDraft(it.id, it.name, formatNumber(it.invested.toDouble()), formatNumber(it.value.toDouble()), it.market)
        }
        mutableStateListOf<ProductDraft>().apply { addAll(saved.ifEmpty { listOf(ProductDraft()) }) }
    }

    val asOf = typedAsOf ?: defaultAsOf(original?.pension, products, state.currentDate).toString()
    val date = parseDate(asOf)?.takeIf { it <= state.currentDate }
    val complete = products.mapNotNull { it.toProduct() }
    val account = if (institution.isBlank() || date == null || complete.size < products.size) null
    else PensionAccount(institution.trim(), date, complete)

    Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        state.screenshotReader?.let { reader ->
            ScreenshotImport(reader) { read ->
                val filled = fillProducts(products, read.products)
                products.clear()
                products.addAll(filled)
                // 금액이 그대로여도 새로 확인한 것이다.
                typedAsOf = (read.asOf?.takeIf { it <= state.currentDate } ?: state.currentDate).toString()
                val untouched = filled.size - read.products.size
                buildString {
                    append("상품 ${read.products.size}개를 채웠습니다. 잘못 읽을 수 있으니 저장하기 전에 금액을 확인하세요.")
                    if (read.products.any { it.invested == null || it.value == null }) append(" 읽지 못한 금액은 비워 두었습니다.")
                    if (untouched > 0) append(" 스크린샷에 없는 상품 ${untouched}개는 그대로입니다.")
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Field("은행·증권사", institution, { institution = it }, Modifier.weight(1f), placeholder = "우리은행")
            Field("기준일", asOf, { typedAsOf = it }, Modifier.weight(1f), placeholder = "2026-01-31")
        }
        if (date == null) Text(
            "기준일은 오늘이나 그 전 날짜를 2026-01-31처럼 적으세요.",
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
        )
        products.forEachIndexed { index, product ->
            HorizontalDivider()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("상품 ${index + 1}", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.weight(1f))
                if (products.size > 1) TextLink("빼기", { products.removeAt(index) })
            }
            Field("상품명", product.name, { products[index] = product.copy(name = it) }, placeholder = "정기예금 1년")
            RadioGroup("보여줄 곳", listOf(Market.KR, Market.US), product.market ?: guessMarket(product.name), { it.title }) {
                products[index] = product.copy(market = it)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Field(
                    "매입금액 (원)", product.invested, { products[index] = product.copy(invested = it) },
                    Modifier.weight(1f), placeholder = "10,000,000",
                )
                Field(
                    "평가금액 (원)", product.value, { products[index] = product.copy(value = it) },
                    Modifier.weight(1f), placeholder = "10,240,000",
                )
            }
        }
        OutlineButton("상품 추가", { products += ProductDraft() }, Modifier.fillMaxWidth())
    }
    Text(
        "아직 투자하지 않은 현금도 상품으로 적으면 합계에 들어갑니다. 적은 내용은 암호화하지 않고 이 컴퓨터에만 저장합니다.",
        Modifier.padding(top = 12.dp),
        color = Palette.muted,
        style = MaterialTheme.typography.bodySmall,
    )
    state.connectError?.let {
        Text(it, Modifier.padding(top = 16.dp), color = MaterialTheme.colorScheme.error)
    }
    PrimaryButton(
        "저장",
        onClick = { account?.let { state.savePension(it, original) } },
        enabled = account != null,
        modifier = Modifier.padding(top = 24.dp).fillMaxWidth(),
        height = 40.dp,
    )
    OutlineButton(cancelLabel, onCancel, Modifier.padding(top = 12.dp).fillMaxWidth(), height = 40.dp)
}
