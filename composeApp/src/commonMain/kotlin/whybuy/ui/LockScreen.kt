package whybuy.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import whybuy.AppLock

@Composable
fun LockScreen(lock: AppLock) = Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
    Column(Modifier.widthIn(max = 440.dp).padding(24.dp)) {
        Text("잠겨 있습니다", style = ThesisType.title)
        Text(
            "Touch ID나 Mac 암호로 열 수 있습니다.",
            Modifier.padding(top = 12.dp),
            color = Palette.muted,
        )
        PrimaryButton(
            if (lock.confirming) "확인 중" else "잠금 풀기",
            onClick = lock::unlock,
            enabled = !lock.confirming,
            modifier = Modifier.padding(top = 32.dp).fillMaxWidth(),
            height = 40.dp,
        )
        lock.error?.let { Text(it, Modifier.padding(top = 16.dp), color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
fun LockMenu(lock: AppLock) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextLink("앱 잠금", { open = true }, enabled = !lock.confirming)
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            shape = Rounded,
            border = BorderStroke(1.dp, Palette.line),
        ) {
            if (lock.enabled) LockMenuItem("지금 잠그기") {
                open = false
                lock.lock()
            }
            LockMenuItem(
                if (lock.enabled) "앱 잠금 끄기" else "앱 잠금 켜기",
                if (lock.enabled) null
                else "앱을 켤 때와 ${AppLock.IDLE_LIMIT.inWholeMinutes}분 동안 쓰지 않았을 때 Touch ID나 Mac 암호를 묻습니다.",
            ) {
                open = false
                lock.changeEnabled(!lock.enabled)
            }
        }
    }
}

@Composable
private fun LockMenuItem(title: String, caption: String? = null, onClick: () -> Unit) = DropdownMenuItem(
    text = {
        Column(Modifier.widthIn(max = 260.dp).padding(vertical = 6.dp)) {
            Text(title)
            caption?.let { Text(it, color = Palette.muted, style = MaterialTheme.typography.bodySmall) }
        }
    },
    onClick = onClick,
)
