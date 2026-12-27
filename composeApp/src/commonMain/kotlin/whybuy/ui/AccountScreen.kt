package whybuy.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import whybuy.*

@Composable
fun AccountScreen(state: AppState, lock: AppLock?) = Column(Modifier.fillMaxSize()) {
    Header(state, lock)
    HorizontalDivider()
    (state.connectError ?: lock?.error)?.let {
        Text(it, Modifier.padding(start = 24.dp, end = 24.dp, top = 12.dp), color = MaterialTheme.colorScheme.error)
    }
    Row(Modifier.weight(1f)) {
        Column(Modifier.weight(1f).fillMaxHeight()) {
            Summary(state)
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilterTabs(if (state.session?.pension != null) listOf(Tab.HOLDINGS) else Tab.entries, state.tab, { it.label }, state::show)
                Spacer(Modifier.weight(1f))
                if (state.tab == Tab.TRADES) FilterTabs(Period.entries, state.period, { it.label }, state::changePeriod)
            }
            LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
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
private fun Header(state: AppState, lock: AppLock?) {
    val session = state.session ?: return
    Row(
        Modifier.fillMaxWidth().height(56.dp).background(Palette.surface).padding(horizontal = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            buildAnnotatedString {
                append("왜")
                withStyle(SpanStyle(color = Palette.primary)) { append("샀지") }
            },
            fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.titleMedium,
        )
        if (session.sample) Text(
            "샘플 데이터 · 실제 시세가 아닙니다",
            color = Palette.muted,
            style = MaterialTheme.typography.bodySmall,
        ) else AccountMenu(state, session)
        Spacer(Modifier.weight(1f))
        if (session.pension == null) TextLink(if (state.refreshing) "불러오는 중" else "새로고침", state::refresh, enabled = !state.refreshing)
        if (!session.sample && state.backupFiles != null) TextLink("백업", { state.openBackup(BackupTab.SAVE) })
        if (lock?.available == true) LockMenu(lock)
        if (session.sample) PrimaryButton("계좌 연결하기", state::disconnect)
        else if (session.pension != null) {
            TextLink("수정", state::startEditing)
            DeletePension(state, session)
        } else if (!session.combined) TextLink("연결 해제", state::disconnect)
    }
}

/** 직접 적은 내용은 다시 불러올 수 없으므로 지우기 전에 묻는다. */
@Composable
private fun DeletePension(state: AppState, session: Session) {
    var asking by remember(session) { mutableStateOf(false) }
    TextLink("삭제", { asking = true })
    if (asking) AlertDialog(
        onDismissRequest = { asking = false },
        title = { Text("${session.shortName}를 삭제할까요?", style = MaterialTheme.typography.titleLarge) },
        text = { Text("적어 둔 상품과 금액이 지워지고 되돌릴 수 없습니다. 다시 추가해도 산 이유는 이어지지 않습니다.") },
        confirmButton = {
            PrimaryButton("삭제", {
                asking = false
                state.disconnect()
            })
        },
        dismissButton = { OutlineButton("취소", { asking = false }) },
        shape = Rounded,
        containerColor = Palette.surface,
    )
}

@Composable
private fun AccountMenu(state: AppState, current: Session) {
    var open by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier.height(32.dp).clip(Rounded).border(1.dp, Palette.input, Rounded)
                .clickable(role = Role.DropdownList) { open = true }
                .padding(horizontal = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                if (current.combined) "${current.label} · ${combinedCaption(current.members)}"
                else listOf(brokerName(current), current.maskedNumber).filter { it.isNotEmpty() }.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
            )
            ChevronDown()
        }
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            shape = Rounded,
            border = BorderStroke(1.dp, Palette.line),
        ) {
            if (state.combinable.size >= 2) {
                AccountItem("모든 계좌", combinedCaption(state.combinable), current.combined) {
                    open = false
                    state.showCombined()
                }
                HorizontalDivider()
            }
            state.accounts.forEach { account ->
                AccountItem(brokerName(account), account.pension?.let { "${formatDate(it.asOf)} 기준" } ?: account.maskedNumber.ifEmpty { "코인" }, account.sameAccount(current)) {
                    open = false
                    state.switchTo(account)
                }
            }
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text("계좌 추가") },
                onClick = {
                    open = false
                    state.startAdding()
                },
            )
        }
    }
}

@Composable
private fun AccountItem(name: String, caption: String, selected: Boolean, onClick: () -> Unit) = DropdownMenuItem(
    text = {
        Column(Modifier.padding(vertical = 6.dp)) {
            Text(name)
            Text(caption, color = Palette.muted, style = MaterialTheme.typography.bodySmall)
        }
    },
    trailingIcon = { if (selected) Text("✓") },
    onClick = onClick,
)

private fun combinedCaption(members: List<Session>): String {
    val pensions = members.count { it.pension != null }
    return listOf("실전투자" to members.size - pensions, "IRP" to pensions)
        .filter { it.second > 0 }.joinToString(" · ") { "${it.first} ${it.second}개" }
}

private fun brokerName(session: Session) =
    // 계좌번호와 모의투자가 없는 거래소는 구분을 붙이지 않는다.
    if (session.broker?.exchange == true || session.pension != null) session.shortName else "${session.broker?.label.orEmpty()} ${session.label}"

@Composable
private fun Summary(state: AppState) {
    val markets = state.session?.markets.orEmpty()
    val kr = state.domestic.valueOrNull
    val us = state.overseas.valueOrNull
    val crypto = state.crypto.valueOrNull
    Column(Modifier.fillMaxWidth().padding(24.dp)) {
        // 일부를 못 불러왔으면 합계인 것처럼 보이지 않게 이름을 바꾼다.
        val loaded = listOfNotNull(
            Market.KR.takeIf { kr != null }, Market.US.takeIf { us != null }, Market.CRYPTO.takeIf { crypto != null },
        )
        val shown = loaded.ifEmpty { markets }
        val label = when {
            shown.size == 1 -> "${shown.single().title} 평가금액"
            Market.CRYPTO in shown -> "평가금액 (${shown.joinToString(" + ") { it.label }})"
            else -> "주식 평가금액 (국내 + 미국)"
        }
        val partial = listOf(kr?.missing, us?.missing, crypto?.missing).any { !it.isNullOrEmpty() }
        Text(
            if (partial) "$label · 불러오지 못한 계좌 제외" else label,
            color = if (partial) MaterialTheme.colorScheme.error else Palette.muted,
            style = MaterialTheme.typography.bodySmall,
        )
        if (loaded.isEmpty()) {
            Text(if (state.refreshing) "불러오는 중" else "—", style = MaterialTheme.typography.headlineLarge)
            return@Column
        }
        val value = (kr?.value ?: 0.0) + (us?.valueKrw ?: 0.0) + (crypto?.value ?: 0.0)
        val profit = (kr?.profit ?: 0.0) + (us?.profitKrw ?: 0.0) + (crypto?.profit ?: 0.0)
        val invested = (kr?.invested ?: 0.0) + (us?.investedKrw ?: 0.0) + (crypto?.invested ?: 0.0)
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
        Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(32.dp)) {
            kr?.let {
                it.deposit?.let { amount -> Figure("원화 예수금", formatMoney(amount, "KRW")) }
                it.depositD2?.let { amount -> Figure("D+2 예수금", formatMoney(amount, "KRW")) }
                it.orderable?.let { amount -> Figure("주문 가능", formatMoney(amount, "KRW")) }
            }
            us?.cash?.forEach { Figure("${it.currency} 예수금", formatMoney(it.amount, it.currency)) }
            crypto?.let {
                Figure("코인 계좌 원화", formatMoney(it.cash, "KRW"))
                if (kr?.deposit == null && kr?.orderable == null) Figure("주문 가능", formatMoney(it.orderable, "KRW"))
            }
            (kr?.holdings.orEmpty() + us?.holdings.orEmpty()).mapNotNull { it.asOf }.takeIf { it.isNotEmpty() }?.let { dates ->
                Figure("IRP 기준일", setOf(dates.min(), dates.max()).joinToString(" ~ ") { formatDate(it) })
            }
        }
    }
}

@Composable
private fun Figure(label: String, value: String) = Column {
    Text(label, color = Palette.muted, style = MaterialTheme.typography.bodySmall)
    Text(value, Modifier.padding(top = 2.dp), fontWeight = FontWeight.Medium)
}

private fun LazyListScope.holdings(state: AppState) {
    fun market(market: Market, load: Load<MarketRows<Holding>>?) {
        if (load == null) return
        val rows = load.map { it.copy(rows = state.sort?.apply(it.rows) ?: it.rows) }
        section(
            state, market, rows, "보유한 ${market.title}이 없습니다.",
            { HoldingHeader(state, rows.valueOrNull?.rows.orEmpty().all { it.manual }) },
        ) { HoldingRow(state, it) }
    }
    val (domestic, overseas) = splitByGroup(
        state.domestic?.map { MarketRows(it.holdings, it.missing) },
        state.overseas?.map { MarketRows(it.holdings, it.missing) },
        { it.group },
        // 합쳐 볼 때는 평가금액이 큰 순서가 기본이다.
        { rows -> if (state.session?.combined == true) rows.sortedByDescending { it.valueKrw } else rows },
    )
    market(Market.KR, domestic)
    market(Market.US, overseas)
    market(Market.CRYPTO, state.crypto?.map { account ->
        MarketRows(
            account.holdings, account.missing,
            account.unpriced.takeIf { it.isNotEmpty() }?.let { "거래되는 시장이 없어 평가금액에서 뺀 코인: ${it.joinToString(", ")}" },
        )
    })
}

private fun LazyListScope.trades(state: AppState) {
    val loads = state.trades.mapValues { (_, load) ->
        load.map {
            MarketRows(it.trades, it.missing, if (it.truncated) "거래가 많아 일부만 표시했습니다. 기간을 줄여서 조회하세요." else null)
        }
    }
    val (domestic, overseas) = splitByGroup(
        loads[Market.KR], loads[Market.US], { it.group }, { rows -> rows.sortedByDescending { it.date } },
    )
    listOf(Market.KR to domestic, Market.US to overseas, Market.CRYPTO to loads[Market.CRYPTO]).forEach { (market, load) ->
        if (load != null) section(state, market, load, "이 기간에 거래한 내역이 없습니다.") { TradeRow(state, it) }
    }
}

private fun <T> LazyListScope.section(
    state: AppState,
    market: Market,
    load: Load<MarketRows<T>>,
    empty: String,
    header: (@Composable () -> Unit)? = null,
    row: @Composable (T) -> Unit,
) {
    val nothing = when (load) {
        Load.Loading -> false
        is Load.Failed -> true
        is Load.Ready -> load.value.rows.isEmpty() && load.value.note == null
    }
    val collapsed = state.isCollapsed(market, nothing)
    // 경고가 접혀 있어도 0건과 조회 실패는 구분되게 한다.
    val caption = when (load) {
        Load.Loading -> null
        is Load.Failed -> "불러오지 못함"
        is Load.Ready -> "${load.value.rows.size}건"
    }
    item { SectionTitle(market.title, caption, collapsed) { state.toggle(market, nothing) } }
    if (collapsed) return
    when (load) {
        Load.Loading -> item { Note("불러오는 중") }
        is Load.Failed -> item { Note(load.message, MaterialTheme.colorScheme.error) }
        is Load.Ready -> {
            val (items, missing, note) = load.value
            missing.forEach { item { Note(it, MaterialTheme.colorScheme.error) } }
            if (items.isEmpty()) item { Note(empty) }
            else header?.let { item { it() } }
            itemsIndexed(items) { _, value -> row(value) }
            if (items.isNotEmpty()) item { HorizontalDivider() }
            note?.let { item { Note(it) } }
        }
    }
}

/** 누르면 그 시장의 목록을 접거나 펼치는 제목. */
@Composable
private fun SectionTitle(title: String, caption: String?, collapsed: Boolean, onToggle: () -> Unit) = Row(
    Modifier.padding(top = 16.dp).fillMaxWidth().clip(Rounded)
        .clickable(onClickLabel = if (collapsed) "펼치기" else "접기", role = Role.Button, onClick = onToggle)
        .semantics { stateDescription = if (collapsed) "접힘" else "펼쳐짐" }
        .padding(12.dp),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Text(title, style = MaterialTheme.typography.titleMedium)
    caption?.let { Text(it, color = Palette.muted, style = MaterialTheme.typography.bodySmall) }
    Spacer(Modifier.weight(1f))
    ChevronDown(if (collapsed) Modifier.rotate(-90f) else Modifier)
}

@Composable
private fun Note(text: String, color: Color = Palette.muted) = Column {
    HorizontalDivider()
    Text(text, Modifier.padding(horizontal = 12.dp, vertical = 20.dp), color = color)
}

/** 열 제목. 누르면 그 열로 정렬한다. 칸 너비는 [HoldingRow]와 같다. */
@Composable
private fun HoldingHeader(state: AppState, manual: Boolean) = Column {
    HorizontalDivider()
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        HoldingColumn.entries.forEach { column ->
            val name = column == HoldingColumn.NAME
            val sort = state.sort?.takeIf { it.column == column }
            Box(Modifier.weight(if (name) 1.2f else 1f), contentAlignment = if (name) Alignment.CenterStart else Alignment.CenterEnd) {
                Text(
                    column.label(manual) + when (sort?.descending) { true -> " ↓"; false -> " ↑"; null -> "" },
                    Modifier.clip(Rounded).clickable(onClickLabel = "정렬", role = Role.Button) { state.sortBy(column) }
                        .semantics {
                            stateDescription = when (sort?.descending) { true -> "내림차순"; false -> "오름차순"; null -> "정렬 안 함" }
                        }
                        .padding(vertical = 8.dp),
                    color = if (sort != null) Palette.ink else Palette.muted,
                    fontWeight = if (sort != null) FontWeight.SemiBold else FontWeight.Normal,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun HoldingRow(state: AppState, holding: Holding) {
    val target = state.target(holding)
    val currency = holding.currency
    val owner = when (holding.accounts.size) {
        0 -> ""
        1 -> " · ${holding.accounts.single().shortName}"
        else -> " · 계좌 ${holding.accounts.size}개"
    }
    ReasonRow(state, target, holding.name, holding.caption + owner) {
        if (holding.manual) {
            Cell(1f, formatMoney(holding.averagePrice * holding.quantity, currency), "매입금액")
            Cell(1f, formatMoney(holding.value, currency), "평가금액")
            Cell(1f, formatSignedMoney(holding.profit, currency), formatRate(holding.profitRate), Palette.change(holding.profit))
            return@ReasonRow
        }
        Cell(
            1f, formatQuantity(holding.quantity) + holding.market.unit,
            if (holding.unknownCost) "평균 —" else "평균 ${formatPrice(holding.averagePrice, holding.market)}",
        )
        Cell(1f, formatMoney(holding.value, currency), "현재 ${formatPrice(holding.currentPrice, holding.market)}")
        if (holding.unknownCost) Cell(1f, "—", "산 가격 모름")
        else Cell(
            1f, formatSignedMoney(holding.profit, currency), formatRate(holding.profitRate),
            Palette.change(holding.profit),
        )
    }
}

@Composable
private fun TradeRow(state: AppState, trade: Trade) {
    val currency = trade.currency
    val owner = trade.account?.let { " · ${it.shortName}" }.orEmpty()
    ReasonRow(state, state.target(trade), trade.name, formatDate(trade.date) + owner) {
        Cell(
            0.7f,
            if (trade.side == TradeSide.OTHER) trade.description else trade.side.label,
            formatQuantity(trade.quantity) + trade.market.unit,
        )
        Cell(1f, formatMoney(trade.amount, currency), "단가 ${formatPrice(trade.price, trade.market, currency)}")
        Cell(0.8f, trade.cost?.let { formatMoney(it, currency) } ?: "—", if (trade.market == Market.CRYPTO) "수수료" else "수수료·세금")
    }
}

/** 적어둔 이유가 있으면 숫자 줄 아래에 고운바탕으로 보여주는 행. 보유 종목과 거래 내역이 함께 쓴다. */
@Composable
private fun ReasonRow(
    state: AppState,
    target: MemoTarget,
    name: String,
    caption: String,
    cells: @Composable RowScope.() -> Unit,
) {
    val reason = state.memoText(target.key).lineSequence().firstOrNull { it.isNotBlank() }
    val selected = state.selected?.key == target.key
    HorizontalDivider()
    Column(
        Modifier.fillMaxWidth()
            .background(if (selected) Palette.accent else Color.Transparent)
            .clickable { state.selected = target }
            .padding(horizontal = 12.dp, vertical = 16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1.2f)) {
                Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                Text(caption, color = Palette.muted, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
            }
            cells()
        }
        reason?.let {
            Text(
                it,
                Modifier.padding(top = 8.dp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = ThesisType.body,
            )
        }
    }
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
    Modifier.width(340.dp).fillMaxHeight().background(Palette.surface)
        .verticalScroll(rememberScrollState()).padding(24.dp),
) {
    val target = state.selected
    if (target == null) {
        Text("왜 샀나요?", style = ThesisType.title)
        Text(
            "종목이나 거래를 선택하면 이유를 적을 수 있습니다.",
            Modifier.padding(top = 8.dp),
            color = Palette.muted,
        )
    } else {
        Text(target.subtitle, color = Palette.muted, style = MaterialTheme.typography.bodySmall)
        Text(target.title, style = MaterialTheme.typography.titleLarge)
        Field(
            if (target.key == target.stockKey) "이 종목을 산 이유" else "이 거래를 한 이유",
            state.memoText(target.key),
            { state.editMemo(target, it) },
            Modifier.padding(top = 20.dp),
            singleLine = false,
            minHeight = 208.dp,
            background = Palette.background,
            style = ThesisType.body,
        )
        Text(
            if (state.session?.sample == true) "샘플에서 적은 메모는 저장되지 않습니다."
            else "입력하면 이 컴퓨터에 자동으로 저장됩니다.",
            Modifier.padding(top = 8.dp),
            color = Palette.muted,
            style = MaterialTheme.typography.bodySmall,
        )
        state.journalLink(target)?.let { WriteOnWeb(it, sell = target.trade?.side == TradeSide.SELL) }
        if (target.key != target.stockKey) RelatedMemo("이 종목을 산 이유", state.memoText(target.stockKey))
        else state.tradeMemos(target.stockKey).forEach { RelatedMemo(it.title, it.text) }
    }
    state.memoError?.let { Text(it, Modifier.padding(top = 16.dp), color = MaterialTheme.colorScheme.error) }
}

@Composable
private fun WriteOnWeb(link: String, sell: Boolean) {
    val browser = LocalUriHandler.current
    var failed by remember(link) { mutableStateOf(false) }
    OutlineButton(
        if (sell) "웹 일지에 매도 넣기" else "웹에 일지 쓰기",
        onClick = { failed = runCatching { browser.openUri(link) }.isFailure },
        modifier = Modifier.padding(top = 20.dp).fillMaxWidth(),
        height = 40.dp,
    )
    Text(
        when {
            failed -> "브라우저를 열지 못했습니다."
            sell -> "브라우저에서 보유 중인 일지를 고르면 이 매도가 들어갑니다. 웹에서 저장해야 올라갑니다."
            else -> "이 거래와 이유를 채운 화면이 브라우저에서 열립니다. 웹에서 저장해야 올라갑니다."
        },
        Modifier.padding(top = 8.dp),
        color = if (failed) MaterialTheme.colorScheme.error else Palette.muted,
        style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
private fun RelatedMemo(title: String, text: String) {
    if (text.isBlank()) return
    ThesisBlock(title, text, Modifier.padding(top = 24.dp))
}
