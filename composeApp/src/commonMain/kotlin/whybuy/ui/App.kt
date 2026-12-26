package whybuy.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import whybuy.AppLock
import whybuy.AppState
import whybuy.Broker
import whybuy.Credentials
import whybuy.Server

@Composable
fun App(state: AppState, lock: AppLock? = null) = WhyBuyTheme {
    Surface(Modifier.fillMaxSize(), color = Palette.background) {
        when {
            lock?.locked == true -> LockScreen(lock)
            state.starting ->
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator()
                        Text("계좌에 연결하고 있습니다", Modifier.padding(top = 16.dp), color = Palette.muted)
                    }
                }
            state.editing != null -> PensionEditScreen(state, state.editing!!)
            state.session == null || state.adding -> ConnectScreen(state)
            else -> AccountScreen(state, lock)
        }
    }
}

@Composable
private fun ConnectScreen(state: AppState) {
    // null이면 키 없이 직접 적는 IRP다.
    var selected by remember { mutableStateOf<Broker?>(Broker.KIWOOM) }
    val broker = selected ?: Broker.KIWOOM
    var account by remember { mutableStateOf("") }
    var server by remember { mutableStateOf(Server.REAL) }
    var appKey by remember { mutableStateOf("") }
    var secretKey by remember { mutableStateOf("") }

    val accountDigits = if (broker == Broker.KIS) account.filter { it in '0'..'9' } else ""

    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 440.dp).padding(vertical = 56.dp, horizontal = 24.dp)) {
            Text(if (state.adding) "계좌 추가" else "오늘, 왜 샀나요?", style = ThesisType.title)
            Text(
                if (selected == null) "은행 앱에서 확인한 금액을 직접 적으세요. 자동으로 갱신되지 않습니다."
                else if (state.adding) "키는 계좌마다 다릅니다. 추가할 계좌로 발급받은 키를 입력하세요."
                else "증권사와 업비트 계좌를 불러오고, 종목마다 산 이유를 적어두세요.",
                Modifier.padding(top = 12.dp, bottom = 32.dp),
                color = Palette.muted,
            )
            RadioGroup("증권사·거래소", Broker.entries + null, selected, { it?.label ?: "IRP 직접 입력" }) { selected = it }
            if (selected == null) {
                PensionForm(
                    state, original = null,
                    cancelLabel = if (state.adding) "취소" else "샘플 데이터로 둘러보기",
                    onCancel = if (state.adding) state::cancelAdding else state::openSample,
                )
                return@Column
            }
            Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (broker != Broker.UPBIT) RadioGroup("구분", Server.entries, server, { it.label }) { server = it }
                if (broker == Broker.KIS) {
                    Field("계좌번호 10자리", account, { account = it }, placeholder = "12345678-01")
                }
                KeyField(broker.keyLabel, appKey) { appKey = it }
                KeyField(broker.secretLabel, secretKey) { secretKey = it }
            }
            Text(
                if (state.persistentKeys) "키는 이 Mac의 키체인에 저장되고 ${broker.label} 서버로만 전송됩니다."
                else "키는 저장되지 않으며 앱을 닫으면 사라집니다.",
                Modifier.padding(top = 12.dp),
                color = Palette.muted,
                style = MaterialTheme.typography.bodySmall,
            )
            val notice = when (broker) {
                Broker.KIWOOM -> null
                Broker.KIS -> "앱을 켜고 처음 조회할 때마다 한국투자증권이 접근토큰 발급 알림톡을 보냅니다."
                Broker.UPBIT -> "업비트 Open API 관리에서 자산조회와 주문조회 권한만 켜고, 이 컴퓨터의 공인 IP를 등록하세요. " +
                    "업비트 계좌는 하나만 연결되며, 다시 연결하면 키가 바뀝니다."
            }
            notice?.let { Text(
                it,
                Modifier.padding(top = 4.dp),
                color = Palette.muted,
                style = MaterialTheme.typography.bodySmall,
            ) }
            state.connectError?.let {
                Text(it, Modifier.padding(top = 16.dp), color = MaterialTheme.colorScheme.error)
            }
            PrimaryButton(
                if (state.connecting) "연결 중" else "계좌 연결",
                onClick = {
                    // 업비트에는 모의투자가 없다.
                    val target = if (broker == Broker.UPBIT) Server.REAL else server
                    state.connect(Credentials(target, appKey.trim(), secretKey.trim(), broker, accountDigits))
                },
                enabled = appKey.isNotBlank() && secretKey.isNotBlank() && !state.connecting &&
                    (broker != Broker.KIS || accountDigits.length == 10),
                modifier = Modifier.padding(top = 24.dp).fillMaxWidth(),
                height = 40.dp,
            )
            OutlineButton(
                if (state.adding) "취소" else "샘플 데이터로 둘러보기",
                onClick = if (state.adding) state::cancelAdding else state::openSample,
                enabled = !state.connecting,
                modifier = Modifier.padding(top = 12.dp).fillMaxWidth(),
                height = 40.dp,
            )
        }
    }
}

@Composable
private fun KeyField(label: String, value: String, onChange: (String) -> Unit) =
    Field(label, value, onChange, visualTransformation = PasswordVisualTransformation())
