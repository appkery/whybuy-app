package whybuy.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object Palette {
    val ink = Color(0xFF171B21)
    val muted = Color(0xFF66707D)
    val line = Color(0xFFE1E5EA)
    val surface = Color.White
    val background = Color(0xFFF4F6F8)
    /** 이유를 적은 곳에 긋는 형광펜 색. 메모 외에는 쓰지 않는다. */
    val highlighter = Color(0xFFFFEF9E)
    // 국내 증권 화면의 관례대로 이익은 빨강, 손실은 파랑.
    val gain = Color(0xFFCF2A36)
    val loss = Color(0xFF1F5FC4)

    fun change(value: Double) = when {
        value > 0 -> gain
        value < 0 -> loss
        else -> muted
    }
}

private const val TABULAR = "tnum"

private fun style(size: Int, line: Int, weight: FontWeight = FontWeight.Normal) =
    TextStyle(fontSize = size.sp, lineHeight = line.sp, fontWeight = weight, fontFeatureSettings = TABULAR)

@Composable
fun WhyBuyTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = lightColorScheme(
        primary = Palette.ink,
        onPrimary = Color.White,
        background = Palette.background,
        onBackground = Palette.ink,
        surface = Palette.surface,
        onSurface = Palette.ink,
        onSurfaceVariant = Palette.muted,
        outline = Color(0xFFB6BEC8),
        outlineVariant = Palette.line,
        secondaryContainer = Color(0xFFE3E8EE),
        onSecondaryContainer = Palette.ink,
        error = Palette.gain,
    ),
    typography = Typography(
        headlineLarge = style(32, 40, FontWeight.Bold),
        titleLarge = style(20, 28, FontWeight.Bold),
        titleMedium = style(15, 22, FontWeight.SemiBold),
        bodyLarge = style(15, 23),
        bodyMedium = style(14, 20),
        bodySmall = style(12, 18),
        labelLarge = style(14, 20, FontWeight.SemiBold),
    ),
    content = content,
)
