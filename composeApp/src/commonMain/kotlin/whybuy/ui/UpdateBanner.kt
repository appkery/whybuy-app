package whybuy.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import whybuy.RELEASE_PAGE
import whybuy.UpdateCheck

/** 화면 맨 위에 새 버전이 나왔다고 알리는 띠. */
@Composable
fun UpdateBanner(update: UpdateCheck, version: String) {
    val browser = LocalUriHandler.current
    Row(
        Modifier.fillMaxWidth().background(Palette.accent).padding(horizontal = 24.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "새 버전이 나왔습니다: $version (지금 쓰는 버전 ${update.current})",
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall,
        )
        TextLink("다운로드 페이지 열기", { browser.openUri(RELEASE_PAGE) })
        TextLink("나중에", update::dismiss)
    }
    HorizontalDivider()
}
