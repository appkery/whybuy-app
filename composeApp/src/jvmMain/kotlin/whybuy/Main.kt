package whybuy

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import io.ktor.client.HttpClient
import io.ktor.client.engine.java.Java
import io.ktor.client.plugins.HttpTimeout
import java.awt.Dimension
import whybuy.kis.KisAccountSource
import whybuy.kis.KisClient
import whybuy.kis.KisTokens
import whybuy.kiwoom.KiwoomAccountSource
import whybuy.kiwoom.KiwoomClient
import whybuy.ui.App

fun main() {
    val http = HttpClient(Java) {
        followRedirects = false
        install(HttpTimeout) {
            connectTimeoutMillis = 10_000
            requestTimeoutMillis = 30_000
        }
    }
    val kisTokens = KisTokens()
    application {
        val scope = rememberCoroutineScope()
        val state = remember {
            AppState(
                scope = scope,
                credentialStore = defaultCredentialStore(),
                memoStore = FileMemoStore(appDataDirectory().resolve("memos.json")),
                connectSource = {
                    when (it.broker) {
                        Broker.KIWOOM -> KiwoomAccountSource(KiwoomClient(http, it))
                        Broker.KIS -> KisAccountSource(KisClient(http, it, kisTokens))
                    }
                },
                webUrl = System.getenv("WHYBUY_WEB_URL") ?: WEB_URL,
            )
        }
        LaunchedEffect(Unit) { state.start() }
        Window(
            title = "왜샀지",
            state = rememberWindowState(size = DpSize(1180.dp, 780.dp)),
            onCloseRequest = {
                state.flushMemos()
                exitApplication()
            },
        ) {
            window.minimumSize = Dimension(980, 620)
            App(state)
        }
    }
}
