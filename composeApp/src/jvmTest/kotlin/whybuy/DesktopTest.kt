package whybuy

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import java.io.File
import java.nio.file.Files
import java.util.UUID
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import org.jetbrains.skia.EncodedImageFormat
import whybuy.ui.App

class DesktopTest {
    @Test
    fun memosSurviveReload() {
        val file = Files.createTempDirectory("whybuy").resolve("nested/memos.json")
        val memos = listOf(Memo("k", "s", "제목", "이유\n\"따옴표\""))
        assertEquals(emptyList(), FileMemoStore(file).load())
        FileMemoStore(file).save(memos)
        assertEquals(memos, FileMemoStore(file).load())
        check("이유" in file.readText())
    }

    @Test
    fun keychainRoundTrip() = runBlocking {
        if (!System.getProperty("os.name").startsWith("Mac")) return@runBlocking
        val store = MacKeychainStore("app.whybuy.test.${UUID.randomUUID()}")
        val first = Credentials(Server.MOCK, "test-app-key", "test \"secret\" ${"x".repeat(200)}")
        try {
            assertNull(store.load())
            store.save(first)
            assertEquals(first, store.load())
            store.save(first.copy(server = Server.REAL))
            assertEquals(Server.REAL, store.load()?.server)
        } finally {
            store.clear()
        }
        assertNull(store.load())
    }

    @Test
    fun movesKeySavedByOldVersion() = runBlocking {
        if (!System.getProperty("os.name").startsWith("Mac")) return@runBlocking
        val id = UUID.randomUUID()
        val old = LegacyKeychainItem("app.whybuy.test.old.$id")
        val key = Credentials(Server.MOCK, "test-app-key", "test-secret")
        ProcessBuilder(
            "/usr/bin/security", "add-generic-password", "-s", "app.whybuy.test.old.$id",
            "-a", MacKeychainStore.ACCOUNT, "-w", Json.encodeToString(key),
        ).start().waitFor()
        val store = MacKeychainStore("app.whybuy.test.new.$id", old)
        try {
            assertEquals(key, store.load())
            assertNull(old.read())
            assertEquals(key, MacKeychainStore("app.whybuy.test.new.$id").load())
        } finally {
            store.clear()
        }
        assertNull(store.load())
    }

    /** 화면이 예외 없이 그려지는지 확인하고, 눈으로 볼 수 있게 build/screens에 남긴다. */
    @Test
    fun rendersEveryScreen() {
        val memos = object : MemoStore {
            override fun load() = emptyList<Memo>()
            override fun save(memos: List<Memo>) = Unit
        }
        val state = AppState(
            CoroutineScope(Dispatchers.Unconfined), SessionCredentialStore(), memos,
            { error("사용하지 않음") }, { LocalDate(2026, 12, 26) },
        )
        state.start()
        render("connect", state)
        state.openSample()
        val holding = state.domestic.valueOrNull!!.holdings.first()
        val trade = state.trades.getValue(Market.KR).valueOrNull!!.trades.first()
        state.editMemo(state.target(holding), "반도체 업황 회복을 기대하고 분할 매수")
        state.editMemo(state.target(trade), "실적 발표 뒤 조정받아 추가 매수")
        state.selected = state.target(holding)
        render("holdings", state)
        state.show(Tab.TRADES)
        render("trades", state)
    }

    private fun render(name: String, state: AppState) {
        val scene = ImageComposeScene(1180, 780, Density(1f)) { App(state) }
        try {
            scene.render(0)
            val image = scene.render(1_000_000_000)
            File("build/screens").apply { mkdirs() }.resolve("$name.png")
                .writeBytes(image.encodeToData(EncodedImageFormat.PNG)!!.bytes)
        } finally {
            scene.close()
        }
    }
}
