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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import whybuy.AppState
import whybuy.PensionAccount
import whybuy.PensionProduct
import whybuy.Session
import whybuy.formatNumber
import whybuy.newPensionProductId
import whybuy.parseDate
import whybuy.parseWon

@Composable
fun PensionEditScreen(state: AppState, session: Session) =
    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 440.dp).padding(vertical = 56.dp, horizontal = 24.dp)) {
            Text("${session.shortName} 수정", style = ThesisType.title)
            Text(
                "은행 앱에서 확인한 금액으로 고치세요. 기준일은 오늘로 바꿔 두었습니다.",
                Modifier.padding(top = 12.dp, bottom = 16.dp),
                color = Palette.muted,
            )
            PensionForm(state, session, "취소", state::cancelEditing)
        }
    }

private data class ProductDraft(
    val id: String = newPensionProductId(),
    val name: String = "",
    val invested: String = "",
    val value: String = "",
) {
    fun toProduct(): PensionProduct? {
        return PensionProduct(
            id, name.trim().ifEmpty { return null }, parseWon(invested) ?: return null, parseWon(value) ?: return null,
        )
    }
}

/** IRP를 직접 적는 칸. [original]이 있으면 그 IRP를 고친다. */
@Composable
fun PensionForm(state: AppState, original: Session?, cancelLabel: String, onCancel: () -> Unit) {
    var institution by remember { mutableStateOf(original?.pension?.institution.orEmpty()) }
    var asOf by remember { mutableStateOf(state.currentDate.toString()) }
    val products = remember {
        val saved = original?.pension?.products.orEmpty().map {
            ProductDraft(it.id, it.name, formatNumber(it.invested.toDouble()), formatNumber(it.value.toDouble()))
        }
        mutableStateListOf<ProductDraft>().apply { addAll(saved.ifEmpty { listOf(ProductDraft()) }) }
    }

    val date = parseDate(asOf)?.takeIf { it <= state.currentDate }
    val complete = products.mapNotNull { it.toProduct() }
    val account = if (institution.isBlank() || date == null || complete.size < products.size) null
    else PensionAccount(institution.trim(), date, complete)

    Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Field("은행·증권사", institution, { institution = it }, Modifier.weight(1f), placeholder = "우리은행")
            Field("기준일", asOf, { asOf = it }, Modifier.weight(1f), placeholder = "2026-01-31")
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
