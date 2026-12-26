package whybuy.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import whybuy.AppState
import whybuy.Credentials
import whybuy.Server

@Composable
fun App(state: AppState) = WhyBuyTheme {
    Surface(Modifier.fillMaxSize(), color = Palette.background) {
        when {
            state.starting || (state.connecting && state.session == null && state.connectError == null) ->
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator()
                        Text("계좌에 연결하고 있습니다", Modifier.padding(top = 16.dp), color = Palette.muted)
                    }
                }
            state.session == null -> ConnectScreen(state)
            else -> AccountScreen(state)
        }
    }
}

@Composable
private fun ConnectScreen(state: AppState) {
    var server by remember { mutableStateOf(Server.REAL) }
    var appKey by remember { mutableStateOf("") }
    var secretKey by remember { mutableStateOf("") }

    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 440.dp).padding(vertical = 56.dp, horizontal = 24.dp)) {
            Text(
                "왜샀지?",
                Modifier.background(Palette.highlighter).padding(horizontal = 6.dp),
                style = MaterialTheme.typography.headlineLarge,
            )
            Text(
                "키움증권 계좌를 불러오고, 종목마다 산 이유를 적어두세요.",
                Modifier.padding(top = 12.dp, bottom = 32.dp),
                color = Palette.muted,
                style = MaterialTheme.typography.bodyLarge,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Server.entries.forEach {
                    FilterChip(selected = server == it, onClick = { server = it }, label = { Text(it.label) })
                }
            }
            Spacer(Modifier.height(12.dp))
            KeyField("App Key", appKey) { appKey = it }
            Spacer(Modifier.height(12.dp))
            KeyField("Secret Key", secretKey) { secretKey = it }
            Text(
                if (state.persistentKeys) "키는 이 Mac의 키체인에 저장되고 키움 서버로만 전송됩니다."
                else "키는 저장되지 않으며 앱을 닫으면 사라집니다.",
                Modifier.padding(top = 12.dp),
                color = Palette.muted,
                style = MaterialTheme.typography.bodySmall,
            )
            state.connectError?.let {
                Text(it, Modifier.padding(top = 16.dp), color = MaterialTheme.colorScheme.error)
            }
            Button(
                onClick = { state.connect(Credentials(server, appKey.trim(), secretKey.trim())) },
                enabled = appKey.isNotBlank() && secretKey.isNotBlank() && !state.connecting,
                modifier = Modifier.padding(top = 24.dp).fillMaxWidth().height(48.dp),
            ) { Text(if (state.connecting) "연결 중" else "계좌 연결") }
            TextButton(onClick = state::openSample, Modifier.fillMaxWidth().padding(top = 4.dp)) {
                Text("샘플 데이터로 둘러보기")
            }
        }
    }
}

@Composable
private fun KeyField(label: String, value: String, onChange: (String) -> Unit) = OutlinedTextField(
    value = value,
    onValueChange = onChange,
    label = { Text(label) },
    singleLine = true,
    visualTransformation = PasswordVisualTransformation(),
    modifier = Modifier.fillMaxWidth(),
)
