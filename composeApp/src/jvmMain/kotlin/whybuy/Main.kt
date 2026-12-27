package whybuy

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import io.ktor.client.HttpClient
import io.ktor.client.engine.java.Java
import io.ktor.client.plugins.HttpTimeout
import java.awt.AWTEvent
import java.awt.Dimension
import java.awt.Toolkit
import java.awt.event.AWTEventListener
import java.awt.event.InputEvent
import java.net.NetworkInterface
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import whybuy.bithumb.BithumbAccountSource
import whybuy.bithumb.BithumbClient
import whybuy.broker.KeyGates
import whybuy.db.DbAccountSource
import whybuy.db.DbClient
import whybuy.kb.KbAccountSource
import whybuy.kb.KbClient
import whybuy.kis.KisAccountSource
import whybuy.kis.KisClient
import whybuy.kis.KisTokens
import whybuy.kiwoom.KiwoomAccountSource
import whybuy.kiwoom.KiwoomClient
import whybuy.ls.LsAccountSource
import whybuy.ls.LsClient
import whybuy.meritz.MeritzAccountSource
import whybuy.meritz.MeritzClient
import whybuy.nh.NhAccountSource
import whybuy.nh.NhClient
import whybuy.toss.TossAccountSource
import whybuy.toss.TossClient
import whybuy.ui.App
import whybuy.upbit.UpbitAccountSource
import whybuy.upbit.UpbitClient

/** 사용자가 앱을 쓰고 있는지 알 수 있는 이벤트와, 앱으로 돌아왔다는 이벤트. */
private const val USER_EVENTS = AWTEvent.KEY_EVENT_MASK or AWTEvent.MOUSE_EVENT_MASK or
    AWTEvent.MOUSE_MOTION_EVENT_MASK or AWTEvent.MOUSE_WHEEL_EVENT_MASK or AWTEvent.WINDOW_FOCUS_EVENT_MASK

/** 메리츠증권에 보내는 12자리 MAC 주소. 읽지 못하면 0으로 채운다. */
private fun readMacAddress(): String = runCatching {
    NetworkInterface.getNetworkInterfaces().asSequence()
        .filter { it.isUp && !it.isLoopback && !it.isVirtual }
        .firstNotNullOfOrNull { it.hardwareAddress?.takeIf { address -> address.size == 6 } }
        ?.joinToString("") { "%02X".format(it) }
}.getOrNull() ?: "000000000000"

fun main() {
    val http = HttpClient(Java) {
        followRedirects = false
        install(HttpTimeout) {
            connectTimeoutMillis = 10_000
            requestTimeoutMillis = 30_000
        }
    }
    val kisTokens = KisTokens()
    val keyGates = KeyGates()
    val macAddress by lazy(::readMacAddress)
    val dataCipher = defaultDataCipher()
    application {
        val scope = rememberCoroutineScope()
        val state = remember {
            AppState(
                scope = scope,
                credentialStore = defaultCredentialStore(),
                memoStore = FileMemoStore(appDataDirectory().resolve("memos$devSuffix.json"), dataCipher),
                connectSource = {
                    when (it.broker) {
                        Broker.KIWOOM -> KiwoomAccountSource(KiwoomClient(http, it))
                        Broker.KIS -> KisAccountSource(KisClient(http, it, kisTokens))
                        Broker.LS -> LsAccountSource(LsClient(http, it, keyGates))
                        Broker.DB -> DbAccountSource(DbClient(http, it, keyGates))
                        Broker.NH -> NhAccountSource(NhClient(http, it, keyGates))
                        Broker.TOSS -> TossAccountSource(TossClient(http, it, keyGates))
                        Broker.MERITZ -> MeritzAccountSource(MeritzClient(http, it, keyGates, macAddress))
                        Broker.KB -> KbAccountSource(KbClient(http, it, keyGates))
                        Broker.UPBIT -> UpbitAccountSource(UpbitClient(http, it))
                        Broker.BITHUMB -> BithumbAccountSource(BithumbClient(http, it))
                    }
                },
                webUrl = System.getenv("WHYBUY_WEB_URL") ?: WEB_URL,
                pensionStore = FilePensionStore(appDataDirectory().resolve("pensions$devSuffix.json"), dataCipher),
                screenshotReader = defaultScreenshotReader(),
                backupFiles = DesktopBackupFiles,
            )
        }
        val lock = remember {
            AppLock(
                scope = scope,
                store = FileLockStore(appDataDirectory().resolve("settings.json")),
                authenticator = defaultAuthenticator(),
                hasContent = { state.session != null },
                onLock = state::flushMemos,
            )
        }
        val update = remember { UpdateCheck(installedVersion) { latestReleaseTag(http) } }
        LaunchedEffect(Unit) { update.watch() }
        LaunchedEffect(Unit) {
            if (lock.locked) lock.unlock()
            // 잠금을 풀기 전에는 키를 읽거나 증권사에 연결하지 않는다.
            snapshotFlow { lock.locked }.first { !it }
            // 실패하면 메모와 IRP를 읽을 때 이유를 보여준다.
            withContext(Dispatchers.IO) { runCatching { dataCipher?.prepare() } }
            state.start()
        }
        LaunchedEffect(Unit) {
            while (true) {
                delay(10.seconds)
                lock.lockIfIdle()
            }
        }
        DisposableEffect(Unit) {
            val listener = AWTEventListener { if (it is InputEvent) lock.used() else lock.lockIfIdle() }
            Toolkit.getDefaultToolkit().addAWTEventListener(listener, USER_EVENTS)
            onDispose { Toolkit.getDefaultToolkit().removeAWTEventListener(listener) }
        }
        Window(
            title = "왜샀지",
            state = rememberWindowState(size = DpSize(1180.dp, 780.dp)),
            onCloseRequest = {
                state.flushMemos()
                exitApplication()
            },
        ) {
            window.minimumSize = Dimension(980, 620)
            App(state, lock, update)
        }
    }
}
