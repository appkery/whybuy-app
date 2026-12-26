package whybuy.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.ripple.RippleAlpha
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RippleConfiguration
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** whybuy-web의 `src/app/globals.css`와 같은 색. 한쪽을 바꾸면 다른 쪽도 맞춘다. */
object Palette {
    val background = Color(0xFFF5F6F3)
    val ink = Color(0xFF17211D)
    val surface = Color.White
    val primary = Color(0xFF14523F)
    val secondary = Color(0xFFE8EBE5)
    val muted = Color(0xFF58645E)
    val accent = Color(0xFFE3EBE5)
    val destructive = Color(0xFFB3261E)
    val line = Color(0xFFD8DCD5)
    val input = Color(0xFFB9C0B8)
    // 국내 증권 화면의 관례대로 이익은 빨강, 손실은 파랑.
    val gain = Color(0xFFC22F23)
    val loss = Color(0xFF1D5BB8)

    fun change(value: Double) = when {
        value > 0 -> gain
        value < 0 -> loss
        else -> ink
    }
}

/** 웹의 `--radius`. */
val Rounded = RoundedCornerShape(8.dp)

/** 화면 글꼴. 웹과 같은 IBM Plex Sans KR. */
expect val sansFamily: FontFamily

/** 큰 제목과 사용자가 적은 이유에만 쓰는 글꼴. 웹의 `font-thesis`와 같은 고운바탕. */
expect val thesisFamily: FontFamily

private fun sans(size: Int, line: Int, weight: FontWeight = FontWeight.Normal) = TextStyle(
    fontFamily = sansFamily, fontSize = size.sp, lineHeight = line.sp, fontWeight = weight,
    fontFeatureSettings = "tnum",
)

private fun thesis(size: Int, line: Int, weight: FontWeight = FontWeight.Normal) =
    TextStyle(fontFamily = thesisFamily, fontSize = size.sp, lineHeight = line.sp, fontWeight = weight)

object ThesisType {
    val title = thesis(30, 38, FontWeight.Bold)
    val body = thesis(18, 29)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WhyBuyTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = lightColorScheme(
        primary = Palette.primary,
        onPrimary = Color.White,
        background = Palette.background,
        onBackground = Palette.ink,
        surface = Palette.surface,
        surfaceContainer = Palette.surface,
        onSurface = Palette.ink,
        onSurfaceVariant = Palette.muted,
        outline = Palette.input,
        outlineVariant = Palette.line,
        secondaryContainer = Palette.secondary,
        onSecondaryContainer = Palette.ink,
        error = Palette.destructive,
    ),
    typography = Typography(
        headlineLarge = sans(30, 38, FontWeight.SemiBold),
        titleLarge = sans(24, 32, FontWeight.Bold),
        titleMedium = sans(18, 28, FontWeight.SemiBold),
        titleSmall = sans(16, 24, FontWeight.SemiBold),
        bodyLarge = sans(16, 24),
        bodyMedium = sans(16, 24),
        bodySmall = sans(14, 20),
        labelLarge = sans(14, 20, FontWeight.Medium),
    ),
) {
    // 클릭한 항목에 남는 음영을 웹의 hover 색 정도로 옅게 한다.
    CompositionLocalProvider(
        LocalRippleConfiguration provides RippleConfiguration(
            rippleAlpha = RippleAlpha(
                pressedAlpha = 0.08f, focusedAlpha = 0.06f, draggedAlpha = 0.08f, hoveredAlpha = 0.04f,
            ),
        ),
        content = content,
    )
}
