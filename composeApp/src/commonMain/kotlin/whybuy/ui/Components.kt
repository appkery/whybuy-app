package whybuy.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// whybuy-web의 버튼, 입력칸, 탭과 같은 모양을 내는 부품.

private val buttonPadding = PaddingValues(horizontal = 12.dp)

@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    height: Dp = 36.dp,
) = Button(
    onClick, modifier.height(height), enabled, Rounded,
    colors = ButtonDefaults.buttonColors(
        disabledContainerColor = Palette.primary.copy(alpha = 0.5f),
        disabledContentColor = Color.White,
    ),
    contentPadding = buttonPadding,
) { Text(text) }

@Composable
fun OutlineButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    height: Dp = 36.dp,
) = OutlinedButton(
    onClick, modifier.height(height).alpha(if (enabled) 1f else 0.5f), enabled, Rounded,
    colors = ButtonDefaults.outlinedButtonColors(
        containerColor = Palette.background,
        contentColor = Palette.ink,
        disabledContainerColor = Palette.background,
        disabledContentColor = Palette.ink,
    ),
    border = BorderStroke(1.dp, Palette.line),
    contentPadding = buttonPadding,
) { Text(text) }

/** 위쪽 메뉴의 글자 링크. 마우스를 올리면 밑줄이 생긴다. */
@Composable
fun TextLink(text: String, onClick: () -> Unit, enabled: Boolean = true) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Text(
        text,
        Modifier.hoverable(interaction).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 6.dp),
        color = if (enabled) Palette.ink else Palette.muted,
        textDecoration = if (hovered && enabled) TextDecoration.Underline else null,
        style = MaterialTheme.typography.bodySmall,
    )
}

/** 고른 항목에 굵은 밑줄을 긋는 탭. */
@Composable
fun <T> FilterTabs(items: List<T>, current: T, label: (T) -> String, onSelect: (T) -> Unit) =
    Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        items.forEach { item ->
            val selected = item == current
            Text(
                label(item),
                Modifier.selectable(selected, role = Role.Tab) { onSelect(item) }
                    .drawBehind {
                        if (selected) drawRect(
                            Palette.ink, Offset(0f, size.height - 2.dp.toPx()), Size(size.width, 2.dp.toPx()),
                        )
                    }
                    .padding(vertical = 6.dp),
                color = if (selected) Palette.ink else Palette.muted,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            )
        }
    }

@Composable
fun <T> RadioGroup(title: String, items: List<T>, current: T, label: (T) -> String, onSelect: (T) -> Unit) =
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = MaterialTheme.typography.labelLarge)
        FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            items.forEach { item ->
                Row(
                    Modifier.selectable(item == current, role = Role.RadioButton) { onSelect(item) }
                        .padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(
                        item == current, onClick = null,
                        colors = RadioButtonDefaults.colors(unselectedColor = Palette.input),
                    )
                    Text(label(item))
                }
            }
        }
    }

/** 여러 개 중 하나를 고르는 상자. 닫힌 모양은 웹의 선택 상자와 같다. */
@Composable
fun <T> Select(title: String, items: List<T>, current: T, label: (T) -> String, onSelect: (T) -> Unit) =
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        var open by remember { mutableStateOf(false) }
        val interaction = remember { MutableInteractionSource() }
        val focused by interaction.collectIsFocusedAsState()
        Text(title, style = MaterialTheme.typography.labelLarge)
        BoxWithConstraints {
            Row(
                Modifier.fillMaxWidth().height(40.dp)
                    .focusRing(focused)
                    .background(Palette.surface, Rounded)
                    .border(1.dp, if (focused) Palette.primary else Palette.input, Rounded)
                    .clickable(interaction, indication = null, role = Role.DropdownList) { open = true }
                    .semantics { contentDescription = title }
                    .padding(horizontal = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(label(current))
                ChevronDown()
            }
            DropdownMenu(
                expanded = open,
                onDismissRequest = { open = false },
                modifier = Modifier.width(maxWidth),
                shape = Rounded,
                border = BorderStroke(1.dp, Palette.line),
            ) {
                items.forEach { item ->
                    DropdownMenuItem(
                        text = { Text(label(item)) },
                        // 목록이 길어도 상자를 덮지 않고 아래에 펼쳐지게 낮춘다.
                        modifier = Modifier.height(36.dp),
                        trailingIcon = { if (item == current) Text("✓") },
                        onClick = {
                            open = false
                            onSelect(item)
                        },
                    )
                }
            }
        }
    }

private fun Modifier.focusRing(focused: Boolean) = drawBehind {
    val ring = 3.dp.toPx()
    if (focused) drawRoundRect(
        Palette.primary.copy(alpha = 0.3f),
        Offset(-ring, -ring),
        Size(size.width + ring * 2, size.height + ring * 2),
        CornerRadius(8.dp.toPx() + ring),
    )
}

/** 이름표가 위에 있는 입력칸. [minHeight]를 키우면 여러 줄을 적는 칸이 된다. */
@Composable
fun Field(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    singleLine: Boolean = true,
    minHeight: Dp = 40.dp,
    background: Color = Palette.surface,
    style: TextStyle = MaterialTheme.typography.bodyLarge,
    visualTransformation: VisualTransformation = VisualTransformation.None,
) = Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    Text(label, style = MaterialTheme.typography.labelLarge)
    BasicTextField(
        value, onChange,
        Modifier.fillMaxWidth().semantics { contentDescription = label },
        textStyle = style.copy(color = Palette.ink),
        singleLine = singleLine,
        visualTransformation = visualTransformation,
        interactionSource = interaction,
        cursorBrush = SolidColor(Palette.primary),
        decorationBox = { input ->
            Box(
                Modifier.fillMaxWidth().heightIn(min = minHeight)
                    .focusRing(focused)
                    .background(background, Rounded)
                    .border(1.dp, if (focused) Palette.primary else Palette.input, Rounded)
                    .padding(if (singleLine) PaddingValues(horizontal = 10.dp) else PaddingValues(16.dp)),
                contentAlignment = if (singleLine) Alignment.CenterStart else Alignment.TopStart,
            ) {
                if (value.isEmpty() && placeholder.isNotEmpty()) Text(placeholder, color = Palette.muted, style = style)
                input()
            }
        },
    )
}

@Composable
fun ChevronDown(modifier: Modifier = Modifier) = Canvas(modifier.size(16.dp)) {
    val u = size.width / 24
    val stroke = 2 * u
    drawLine(Palette.muted, Offset(6 * u, 9 * u), Offset(12 * u, 15 * u), stroke, StrokeCap.Round)
    drawLine(Palette.muted, Offset(12 * u, 15 * u), Offset(18 * u, 9 * u), stroke, StrokeCap.Round)
}

/** 적어 둔 이유를 왼쪽에 굵은 선을 그어 보여주는 구역. 웹의 일지 화면과 같다. */
@Composable
fun ThesisBlock(title: String, text: String, modifier: Modifier = Modifier) = Column(
    modifier.fillMaxWidth()
        .background(Palette.background)
        .drawBehind { drawRect(Palette.primary, size = Size(4.dp.toPx(), size.height)) }
        .padding(start = 20.dp, end = 16.dp, top = 16.dp, bottom = 16.dp),
) {
    Text(title, color = Palette.primary, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall)
    Text(text, Modifier.padding(top = 8.dp), style = ThesisType.body)
}
