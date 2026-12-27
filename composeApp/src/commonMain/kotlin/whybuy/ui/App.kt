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
import whybuy.BackupTab
import whybuy.Broker
import whybuy.Credentials
import whybuy.Server
import whybuy.UpdateCheck

@Composable
fun App(state: AppState, lock: AppLock? = null, update: UpdateCheck? = null) = WhyBuyTheme {
    Surface(Modifier.fillMaxSize(), color = Palette.background) {
        Column {
            update?.available?.let { UpdateBanner(update, it) }
            Box(Modifier.weight(1f)) { Screen(state, lock) }
        }
        val files = state.backupFiles
        val tab = state.backupTab
        if (files != null && tab != null && lock?.locked != true) BackupDialog(state, files, tab)
    }
}

@Composable
private fun Screen(state: AppState, lock: AppLock?) = when {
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

private const val UNVERIFIED_NUMBER = "증권사가 키의 계좌번호를 알려주지 않아, 적은 번호로 계좌를 구분합니다. 키를 발급받은 계좌의 번호를 적으세요."

@Composable
private fun ConnectScreen(state: AppState) {
    // null이면 키 없이 직접 적는 IRP다.
    var selected by remember { mutableStateOf<Broker?>(Broker.KIWOOM) }
    val broker = selected ?: Broker.KIWOOM
    var account by remember { mutableStateOf("") }
    var server by remember { mutableStateOf(Server.REAL) }
    var appKey by remember { mutableStateOf("") }
    var secretKey by remember { mutableStateOf("") }

    val accountDigits = if (broker.accountDigits != null) account.filter { it in '0'..'9' } else ""

    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 440.dp).padding(vertical = 56.dp, horizontal = 24.dp)) {
            Text(if (state.adding) "계좌 추가" else "오늘, 왜 샀나요?", style = ThesisType.title)
            Text(
                if (selected == null) "은행 앱에서 확인한 금액을 직접 적으세요. 자동으로 갱신되지 않습니다."
                else if (state.adding) "키는 계좌마다 다릅니다. 추가할 계좌로 발급받은 키를 입력하세요."
                else "증권사와 코인 거래소 계좌를 불러오고, 종목마다 산 이유를 적어두세요.",
                Modifier.padding(top = 12.dp, bottom = 32.dp),
                color = Palette.muted,
            )
            Select("증권사·거래소", Broker.entries + null, selected, { it?.label ?: "IRP 직접 입력" }) { selected = it }
            if (selected == null) {
                PensionForm(
                    state, original = null,
                    cancelLabel = if (state.adding) "취소" else "샘플 데이터로 둘러보기",
                    onCancel = if (state.adding) state::cancelAdding else state::openSample,
                )
                return@Column
            }
            Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (broker.hasMock) RadioGroup("구분", Server.entries, server, { it.label }) { server = it }
                broker.accountDigits?.let { digits ->
                    Field(
                        if (digits.first == digits.last) "계좌번호 ${digits.first}자리" else "계좌번호",
                        account, { account = it },
                        placeholder = if (broker == Broker.KIS) "12345678-01" else "숫자만 입력해도 됩니다",
                    )
                }
                KeyField(broker.keyLabel, appKey) { appKey = it }
                KeyField(broker.secretLabel, secretKey) { secretKey = it }
            }
            Text(
                state.keyLocation?.let { "키는 ${it}에 저장되고 ${broker.label} 서버로만 전송됩니다." }
                    ?: "키는 저장되지 않으며 앱을 닫으면 사라집니다.",
                Modifier.padding(top = 12.dp),
                color = Palette.muted,
                style = MaterialTheme.typography.bodySmall,
            )
            val notice = when (broker) {
                Broker.KIWOOM -> null
                Broker.KIS -> "앱을 켜고 처음 조회할 때마다 한국투자증권이 접근토큰 발급 알림톡을 보냅니다."
                Broker.LS -> null
                Broker.DB -> UNVERIFIED_NUMBER
                Broker.NH -> "앱을 켜고 처음 조회할 때마다 NH투자증권이 접근토큰 발급 알림을 보냅니다. N2(엔투) 키는 지원하지 않습니다."
                Broker.TOSS -> "토스증권 Open API 설정에 이 컴퓨터의 공인 IP를 등록하세요. " +
                    "토큰을 하나만 쓸 수 있어, 같은 키를 쓰는 다른 프로그램은 연결이 끊깁니다."
                Broker.MERITZ -> "$UNVERIFIED_NUMBER 메리츠증권이 요구해 이 컴퓨터의 MAC 주소도 함께 전송합니다."
                Broker.KB -> UNVERIFIED_NUMBER
                Broker.UPBIT -> "업비트 Open API 관리에서 자산조회와 주문조회 권한만 켜고, 이 컴퓨터의 공인 IP를 등록하세요. " +
                    "업비트 계좌는 하나만 연결되며, 다시 연결하면 키가 바뀝니다."
                Broker.BITHUMB -> "빗썸 API 관리에서 자산조회와 주문조회 권한만 켜고, 이 컴퓨터의 공인 IP를 등록하세요. " +
                    "빗썸 계좌는 하나만 연결되며, 다시 연결하면 키가 바뀝니다."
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
                    val target = if (broker.hasMock) server else Server.REAL
                    state.connect(Credentials(target, appKey.trim(), secretKey.trim(), broker, accountDigits))
                },
                enabled = appKey.isNotBlank() && secretKey.isNotBlank() && !state.connecting &&
                    broker.accountDigits.let { it == null || accountDigits.length in it },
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
            // 새 컴퓨터에서는 계좌를 연결하기 전에 복원할 수 있어야 한다.
            if (!state.adding && state.backupFiles != null) Box(Modifier.padding(top = 12.dp).align(Alignment.CenterHorizontally)) {
                TextLink("백업에서 메모 복원", { state.openBackup(BackupTab.RESTORE) }, enabled = !state.connecting)
            }
        }
    }
}

/** 적은 내용을 가리는 입력칸. */
@Composable
internal fun KeyField(label: String, value: String, onChange: (String) -> Unit) =
    Field(label, value, onChange, visualTransformation = PasswordVisualTransformation())
