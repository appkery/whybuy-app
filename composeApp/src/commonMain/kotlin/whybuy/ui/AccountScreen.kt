package whybuy.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import whybuy.*

@Composable
fun AccountScreen(state: AppState) = Column(Modifier.fillMaxSize()) {
    Header(state)
    HorizontalDivider()
    Row(Modifier.weight(1f)) {
        Column(Modifier.weight(1f).fillMaxHeight()) {
            Summary(state)
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Tab.entries.forEach {
                    FilterChip(selected = state.tab == it, onClick = { state.show(it) }, label = { Text(it.label) })
                }
                Spacer(Modifier.weight(1f))
                if (state.tab == Tab.TRADES) Period.entries.forEach {
                    FilterChip(
                        selected = state.period == it,
                        onClick = { state.changePeriod(it) },
                        label = { Text(it.label) },
                    )
                }
            }
            LazyColumn(Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
                when (state.tab) {
                    Tab.HOLDINGS -> holdings(state)
                    Tab.TRADES -> trades(state)
                }
                item { Spacer(Modifier.padding(16.dp)) }
            }
        }
        VerticalDivider()
        MemoPanel(state)
    }
}

@Composable
private fun Header(state: AppState) {
    val session = state.session ?: return
    Row(
        Modifier.fillMaxWidth().background(Palette.surface).padding(horizontal = 24.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("WhyBuy", style = MaterialTheme.typography.titleMedium)
        Text(
            if (session.sample) "샘플 데이터 · 실제 시세가 아닙니다"
            else "키움증권 ${session.label} · ${maskAccount(session.account)}",
            Modifier.padding(start = 16.dp),
            color = Palette.muted,
        )
        Spacer(Modifier.weight(1f))
        TextButton(onClick = state::refresh, enabled = !state.refreshing) {
            Text(if (state.refreshing) "불러오는 중" else "새로고침")
        }
        TextButton(onClick = state::disconnect) { Text(if (session.sample) "계좌 연결하기" else "연결 해제") }
    }
}

@Composable
private fun Summary(state: AppState) {
    val kr = state.domestic.valueOrNull
    val us = state.overseas.valueOrNull
    Column(Modifier.fillMaxWidth().padding(24.dp)) {
        // 한쪽을 못 불러왔으면 합계인 것처럼 보이지 않게 이름을 바꾼다.
        val label = when {
            kr != null && us != null -> "주식 평가금액 (국내 + 미국)"
            kr != null -> "국내 주식 평가금액"
            us != null -> "미국 주식 평가금액"
            else -> "주식 평가금액"
        }
        Text(label, color = Palette.muted)
        if (kr == null && us == null) {
            Text(if (state.refreshing) "불러오는 중" else "—", style = MaterialTheme.typography.headlineLarge)
            return@Column
        }
        val value = (kr?.value ?: 0.0) + (us?.valueKrw ?: 0.0)
        val profit = (kr?.profit ?: 0.0) + (us?.profitKrw ?: 0.0)
        val invested = (kr?.invested ?: 0.0) + (us?.investedKrw ?: 0.0)
        Row(verticalAlignment = Alignment.Bottom) {
            Text(formatMoney(value, "KRW"), style = MaterialTheme.typography.headlineLarge)
            Text(
                formatSignedMoney(profit, "KRW") +
                    if (invested > 0) "  ${formatRate(profit / invested * 100)}" else "",
                Modifier.padding(start = 16.dp, bottom = 6.dp),
                color = Palette.change(profit),
                style = MaterialTheme.typography.titleMedium,
            )
        }
        Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(32.dp)) {
            kr?.let {
                Figure("원화 예수금", formatMoney(it.deposit, "KRW"))
                Figure("D+2 예수금", formatMoney(it.depositD2, "KRW"))
                Figure("주문 가능", formatMoney(it.orderable, "KRW"))
            }
            us?.cash?.forEach { Figure("${it.currency} 예수금", formatMoney(it.amount, it.currency)) }
        }
    }
}

@Composable
private fun Figure(label: String, value: String) = Column {
    Text(label, color = Palette.muted, style = MaterialTheme.typography.bodySmall)
    Text(value, style = MaterialTheme.typography.titleMedium)
}

private fun LazyListScope.holdings(state: AppState) {
    section("국내 주식", state.domestic, "보유한 국내 주식이 없습니다.", { it.holdings }) { HoldingRow(state, it) }
    section("미국 주식", state.overseas, "보유한 미국 주식이 없습니다.", { it.holdings }) { HoldingRow(state, it) }
}

private fun LazyListScope.trades(state: AppState) {
    Market.entries.forEach { market ->
        val load = state.trades[market] ?: Load.Loading
        section("${market.label} 주식", load, "이 기간에 거래한 내역이 없습니다.", { it.trades }) { TradeRow(state, it) }
        if (load.valueOrNull?.truncated == true) item {
            Note("거래가 많아 일부만 표시했습니다. 기간을 줄여서 조회하세요.")
        }
    }
}

private fun <S, T> LazyListScope.section(
    title: String,
    load: Load<S>,
    empty: String,
    rows: (S) -> List<T>,
    row: @Composable (T) -> Unit,
) {
    item { Text(title, Modifier.padding(top = 20.dp, bottom = 8.dp), style = MaterialTheme.typography.titleMedium) }
    when (load) {
        Load.Loading -> item { Note("불러오는 중") }
        is Load.Failed -> item { Note(load.message, MaterialTheme.colorScheme.error) }
        is Load.Ready -> {
            val items = rows(load.value)
            if (items.isEmpty()) item { Note(empty) }
            itemsIndexed(items) { _, value -> row(value) }
        }
    }
}

@Composable
private fun Note(text: String, color: Color = Palette.muted) =
    Text(text, Modifier.padding(vertical = 12.dp), color = color)

@Composable
private fun HoldingRow(state: AppState, holding: Holding) {
    val target = state.target(holding)
    val currency = holding.market.currency
    ReasonRow(state, target, holding.name, holding.symbol) {
        Cell(1f, "${formatQuantity(holding.quantity)}주", "평균 ${formatMoney(holding.averagePrice, currency)}")
        Cell(1f, formatMoney(holding.value, currency), "현재 ${formatMoney(holding.currentPrice, currency)}")
        Cell(
            1f, formatSignedMoney(holding.profit, currency), formatRate(holding.profitRate),
            Palette.change(holding.profit),
        )
    }
}

@Composable
private fun TradeRow(state: AppState, trade: Trade) {
    val currency = trade.market.currency
    ReasonRow(state, state.target(trade), trade.name, formatDate(trade.date)) {
        Cell(
            0.7f,
            if (trade.side == TradeSide.OTHER) trade.description else trade.side.label,
            "${formatQuantity(trade.quantity)}주",
        )
        Cell(1f, formatMoney(trade.amount, currency), "단가 ${formatMoney(trade.price, currency)}")
        Cell(0.8f, formatMoney(trade.cost, currency), "수수료·세금")
    }
}

/** 숫자 줄 아래에 산 이유를 형광펜으로 보여주는 행. 보유 종목과 거래 내역이 함께 쓴다. */
@Composable
private fun ReasonRow(
    state: AppState,
    target: MemoTarget,
    name: String,
    caption: String,
    cells: @Composable RowScope.() -> Unit,
) {
    val reason = state.memoText(target.key)
    val selected = state.selected?.key == target.key
    Column(
        Modifier.fillMaxWidth()
            .background(if (selected) Color(0xFFE6EBF1) else Palette.surface)
            .clickable { state.selected = target }
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1.2f)) {
                Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                Text(caption, color = Palette.muted, style = MaterialTheme.typography.bodySmall)
            }
            cells()
        }
        Text(
            reason.lineSequence().firstOrNull { it.isNotBlank() } ?: "이유 적기",
            Modifier.padding(top = 6.dp)
                .background(if (reason.isBlank()) Color.Transparent else Palette.highlighter)
                .padding(horizontal = if (reason.isBlank()) 0.dp else 4.dp),
            color = if (reason.isBlank()) Palette.muted else Palette.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodySmall,
        )
    }
    HorizontalDivider()
}

@Composable
private fun RowScope.Cell(weight: Float, main: String, sub: String, color: Color = Palette.ink) =
    Column(Modifier.weight(weight), horizontalAlignment = Alignment.End) {
        Text(main, color = color, maxLines = 1, textAlign = TextAlign.End)
        Text(
            sub,
            color = if (color == Palette.ink) Palette.muted else color,
            maxLines = 1,
            textAlign = TextAlign.End,
            style = MaterialTheme.typography.bodySmall,
        )
    }

@Composable
private fun MemoPanel(state: AppState) = Column(
    Modifier.width(320.dp).fillMaxHeight().background(Palette.surface)
        .verticalScroll(rememberScrollState()).padding(24.dp),
) {
    val target = state.selected
    if (target == null) {
        Text("왜샀지?", style = MaterialTheme.typography.titleLarge)
        Text(
            "종목이나 거래를 선택하면 이유를 적을 수 있습니다.",
            Modifier.padding(top = 8.dp),
            color = Palette.muted,
        )
    } else {
        Text(target.title, style = MaterialTheme.typography.titleLarge)
        Text(target.subtitle, color = Palette.muted)
        OutlinedTextField(
            value = state.memoText(target.key),
            onValueChange = { state.editMemo(target, it) },
            label = { Text(if (target.key == target.stockKey) "이 종목을 산 이유" else "이 거래를 한 이유") },
            modifier = Modifier.fillMaxWidth().padding(top = 16.dp).heightIn(min = 200.dp),
        )
        Text(
            if (state.session?.sample == true) "샘플에서 적은 메모는 저장되지 않습니다."
            else "입력하면 이 컴퓨터에 자동으로 저장됩니다.",
            Modifier.padding(top = 8.dp),
            color = Palette.muted,
            style = MaterialTheme.typography.bodySmall,
        )
        if (target.key != target.stockKey) RelatedMemo("이 종목을 산 이유", state.memoText(target.stockKey))
        else state.tradeMemos(target.stockKey).forEach { RelatedMemo(it.title, it.text) }
    }
    state.memoError?.let { Text(it, Modifier.padding(top = 16.dp), color = MaterialTheme.colorScheme.error) }
}

@Composable
private fun RelatedMemo(title: String, text: String) {
    if (text.isBlank()) return
    Column(Modifier.padding(top = 20.dp)) {
        Text(title, color = Palette.muted, style = MaterialTheme.typography.bodySmall)
        Box(Modifier.padding(top = 4.dp).background(Palette.highlighter).padding(horizontal = 6.dp, vertical = 4.dp)) {
            Text(text)
        }
    }
}
