package whybuy

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.unit.Density
import java.awt.Container
import java.io.File
import java.nio.file.Files
import java.text.Normalizer
import java.util.UUID
import kotlin.io.path.exists
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import org.jetbrains.skia.EncodedImageFormat
import whybuy.ui.App

class DesktopTest {
    /** 이 컴퓨터에서 실제로 쓰는 방식으로 암호화한다. 키체인 항목은 끝나면 지운다. */
    private fun withCipher(block: (DataCipher) -> Unit) {
        val service = "app.whybuy.test.${UUID.randomUUID()}"
        when {
            isMac -> try {
                block(KeychainCipher(service))
            } finally {
                MacKeychain.delete(service, MacKeychainStore.ACCOUNT)
            }
            isWindows -> block(WindowsDataCipher)
        }
    }

    private val memos = listOf(Memo("k", "s", "제목", "이유\n\"따옴표\""))

    @Test
    fun memosSurviveReload() = withCipher { cipher ->
        val file = Files.createTempDirectory("whybuy").resolve("nested/memos.json")
        assertEquals(emptyList(), FileMemoStore(file, cipher).load())
        FileMemoStore(file, cipher).save(memos)
        assertEquals(memos, FileMemoStore(file, cipher).load())
        assertFalse("이유" in file.readText())
    }

    /** 암호화할 방법이 없는 운영체제에서는 예전처럼 그대로 저장한다. */
    @Test
    fun memosSurviveReloadWithoutCipher() {
        val file = Files.createTempDirectory("whybuy").resolve("memos.json")
        FileMemoStore(file, null).save(memos)
        assertEquals(memos, FileMemoStore(file, null).load())
        assertTrue("이유" in file.readText())
    }

    @Test
    fun encryptsPlainFileOnFirstLoad() = withCipher { cipher ->
        val file = Files.createTempDirectory("whybuy").resolve("memos.json")
        FileMemoStore(file, null).save(memos)
        assertEquals(memos, FileMemoStore(file, cipher).load())
        assertFalse("이유" in file.readText())
        assertEquals(memos, FileMemoStore(file, cipher).load())
        assertEquals(listOf(file), Files.list(file.parent).use { it.toList() })
    }

    /** 암호화하지 못하거나 읽지 못한 예전 파일은 건드리지 않는다. */
    @Test
    fun keepsPlainFileWhenItCannotBeConverted() {
        val broken = object : DataCipher {
            override fun encrypt(plain: ByteArray) = error("키체인 접근이 허용되지 않았습니다.")
            override fun decrypt(encrypted: ByteArray) = error("키체인 접근이 허용되지 않았습니다.")
        }
        val file = Files.createTempDirectory("whybuy").resolve("memos.json")
        FileMemoStore(file, null).save(memos)
        val before = file.readText()
        assertEquals(memos, FileMemoStore(file, broken).load())
        assertEquals(before, file.readText())
        withCipher { cipher ->
            file.writeText("[{")
            assertFailsWith<IllegalArgumentException> { FileMemoStore(file, cipher).load() }
            assertEquals("[{", file.readText())
        }
    }

    @Test
    fun rejectsDamagedFile() = withCipher { cipher ->
        val file = Files.createTempDirectory("whybuy").resolve("memos.json")
        FileMemoStore(file, cipher).save(memos)
        val saved = file.readBytes()
        file.writeBytes(saved.copyOf().also { it[it.lastIndex] = (it.last() + 1).toByte() })
        assertFailsWith<IllegalStateException> { FileMemoStore(file, cipher).load() }
        file.writeBytes(saved.copyOf(22))
        assertFailsWith<IllegalStateException> { FileMemoStore(file, cipher).load() }
    }

    @Test
    fun dataKeyIsReusedAndNeverReplacedOnRead() {
        if (!isMac) return
        val service = "app.whybuy.test.${UUID.randomUUID()}"
        try {
            val encrypted = KeychainCipher(service).encrypt("내용".encodeToByteArray())
            // 앱을 다시 켜면 키체인에서 같은 키를 읽는다.
            assertEquals("내용", KeychainCipher(service).decrypt(encrypted).decodeToString())
            MacKeychain.delete(service, MacKeychainStore.ACCOUNT)
            assertFailsWith<IllegalStateException> { KeychainCipher(service).decrypt(encrypted) }
            assertNull(MacKeychain.read(service, MacKeychainStore.ACCOUNT))
        } finally {
            MacKeychain.delete(service, MacKeychainStore.ACCOUNT)
        }
    }

    @Test
    fun keychainRoundTrip() = runBlocking {
        if (!System.getProperty("os.name").startsWith("Mac")) return@runBlocking
        val store = MacKeychainStore("app.whybuy.test.${UUID.randomUUID()}")
        val first = Credentials(Server.MOCK, "test-app-key", "test \"secret\" ${"x".repeat(200)}")
        try {
            assertEquals(emptyList(), store.load())
            val one = listOf(SavedAccount(first, "1111"))
            store.save(one)
            assertEquals(one, store.load())
            val two = one + SavedAccount(first.copy(server = Server.REAL), "2222")
            store.save(two)
            assertEquals(two, store.load())
        } finally {
            store.save(emptyList())
        }
        assertEquals(emptyList(), store.load())
    }

    @Test
    fun readsSingleKeyFormat() = runBlocking {
        if (!System.getProperty("os.name").startsWith("Mac")) return@runBlocking
        val service = "app.whybuy.test.${UUID.randomUUID()}"
        val key = Credentials(Server.MOCK, "test-app-key", "test-secret")
        val store = MacKeychainStore(service)
        try {
            val old = """{"server":"MOCK","appKey":"test-app-key","secretKey":"test-secret"}"""
            MacKeychain.add(service, MacKeychainStore.ACCOUNT, old.encodeToByteArray())
            assertEquals(listOf(SavedAccount(key)), store.load())
        } finally {
            store.save(emptyList())
        }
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
            assertEquals(listOf(SavedAccount(key)), store.load())
            assertNull(old.read())
            assertEquals(listOf(SavedAccount(key)), MacKeychainStore("app.whybuy.test.new.$id").load())
        } finally {
            store.save(emptyList())
        }
        assertEquals(emptyList(), store.load())
    }

    /** 창을 띄우지 않는 방식으로 macOS에 물어 답이 돌아오는지 본다. 두 번 물어 블록을 다시 쓸 수 있는지도 확인한다. */
    @Test
    fun macAnswersAuthentication() = runBlocking {
        if (!System.getProperty("os.name").startsWith("Mac")) return@runBlocking
        repeat(2) {
            assertEquals(MacAuthenticator.NOT_INTERACTIVE, MacAuthenticator.evaluate("테스트", interactive = false))
        }
    }

    @Test
    fun windowsKeysRoundTrip() = runBlocking {
        if (!System.getProperty("os.name").startsWith("Windows")) return@runBlocking
        val file = Files.createTempDirectory("whybuy").resolve("nested/credentials.bin")
        val store = WindowsCredentialStore(file)
        assertEquals(emptyList(), store.load())
        val one = SavedAccount(Credentials(Server.MOCK, "test-app-key", "test \"secret\" ${"x".repeat(200)}"), "1111")
        store.save(listOf(one))
        // 계좌가 늘어 길어져도 저장된다.
        val many = List(20) { one.copy(number = "$it") }
        store.save(many)
        assertEquals(many, WindowsCredentialStore(file).load())
        assertFalse("test-app-key" in file.readBytes().decodeToString())
        file.writeText("깨진 파일")
        assertFailsWith<CorruptCredentialsException> { store.load() }
        store.save(emptyList())
        assertFalse(file.exists())
    }

    /** 확인 창은 띄우지 않고 Windows Hello가 답하는지만 본다. 설정하지 않은 PC에서는 0이 아닌 값이 온다. */
    @Test
    fun windowsAnswersAvailability() {
        if (!System.getProperty("os.name").startsWith("Windows")) return
        repeat(2) { assertTrue(WindowsAuthenticator.availability() in 0..4) }
    }

    @Test
    fun lockSettingSurvivesReload() {
        val file = Files.createTempDirectory("whybuy").resolve("nested/settings.json")
        assertEquals(false, FileLockStore(file).load())
        FileLockStore(file).save(true)
        assertEquals(true, FileLockStore(file).load())
        FileLockStore(file).save(false)
        assertEquals(false, FileLockStore(file).load())
        file.writeText("{")
        assertEquals(true, FileLockStore(file).load())
    }

    @Test
    fun rendersLock() {
        val memos = object : MemoStore {
            override fun load() = emptyList<Memo>()
            override fun save(memos: List<Memo>) = Unit
        }
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val state = AppState(
            scope, SessionCredentialStore(), memos, { error("사용하지 않음") }, { LocalDate(2026, 12, 26) },
        )
        state.start()
        state.openSample()
        val store = object : LockStore {
            override fun load() = false
            override fun save(enabled: Boolean) = Unit
        }
        val yes = object : Authenticator {
            override val method = "Touch ID나 Mac 암호"
            override suspend fun authenticate(reason: String) = true
        }
        val lock = AppLock(scope, store, yes, { true }, {})
        render("lock-menu-off", state, click = Offset(1000f, 28f), lock = lock)
        lock.changeEnabled(true)
        render("lock-menu-on", state, click = Offset(1000f, 28f), lock = lock)
        lock.lock()
        render("locked", state, lock = lock)
    }

    @Test
    fun rendersUpdateBanner() = runBlocking {
        val memos = object : MemoStore {
            override fun load() = emptyList<Memo>()
            override fun save(memos: List<Memo>) = Unit
        }
        val state = AppState(
            CoroutineScope(Dispatchers.Unconfined), SessionCredentialStore(), memos,
            { error("사용하지 않음") }, { LocalDate(2026, 12, 26) },
        )
        state.start()
        val update = UpdateCheck("1.1.0") { "v1.2.0" }
        update.check()
        render("update-connect", state, update = update)
        state.openSample()
        val opened = mutableListOf<String>()
        render("update", state, click = Offset(1040f, 18f), openUri = opened::add, update = update)
        assertEquals(listOf(RELEASE_PAGE), opened)
        render("update-dismissed", state, click = Offset(1135f, 18f), update = update)
        assertNull(update.available)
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
        render("connect-menu", state, click = SELECT)
        // 계좌번호와 안내가 함께 나오는 증권사도 남긴다.
        render("connect-meritz", state, click = SELECT, then = Offset(590f, 538f))
        state.openSample()
        val holding = state.domestic.valueOrNull!!.holdings.first()
        val trade = state.trades.getValue(Market.KR).valueOrNull!!.trades.first()
        state.editMemo(state.target(holding), "반도체 업황 회복을 기대하고 분할 매수")
        state.editMemo(state.target(trade), "실적 발표 뒤 조정받아 추가 매수")
        state.selected = state.target(holding)
        render("holdings", state)
        render("holdings-collapsed", state, click = Offset(100f, 312f))
        assertTrue(state.isCollapsed(Market.KR, empty = false))
        state.toggle(Market.KR, empty = false)
        render("holdings-sorted", state, click = Offset(796f, 354f))
        assertEquals(HoldingSort(HoldingColumn.RATE, descending = true), state.sort)
        state.show(Tab.TRADES)
        render("trades", state)
    }

    @Test
    fun rendersAccountMenu() {
        val memos = object : MemoStore {
            override fun load() = emptyList<Memo>()
            override fun save(memos: List<Memo>) = Unit
        }
        val today = LocalDate(2026, 12, 26)
        val sample = SampleAccountSource(today)
        var failing = false
        val state = AppState(
            CoroutineScope(Dispatchers.Unconfined), SessionCredentialStore(), memos,
            { key ->
                object : AccountSource by sample {
                    override val markets =
                        if (key.broker.exchange) listOf(Market.CRYPTO) else listOf(Market.KR, Market.US)
                    override suspend fun accountNumber() = if (key.broker.exchange) key.broker.name else key.appKey
                    override suspend fun domestic() =
                        if (failing && key.broker == Broker.KIS) error("서버에 연결하지 못했습니다.") else sample.domestic()
                }
            },
            { today },
        )
        state.start()
        state.connect(Credentials(Server.REAL, "1234567811", "secret"))
        state.connect(Credentials(Server.REAL, "8765432101", "secret", Broker.KIS, "8765432101"))
        render("accounts", state, click = Offset(200f, 28f))
        state.show(Tab.TRADES)
        val trade = state.trades.getValue(Market.KR).valueOrNull!!.trades.first()
        state.selected = state.target(trade)
        state.editMemo(state.target(trade), "실적 발표 뒤 조정받아 추가 매수")
        val opened = mutableListOf<String>()
        render("write-on-web", state, click = Offset(1010f, 462f), openUri = opened::add)
        assertEquals(listOf(state.journalLink(state.target(trade))), opened.toList<String?>())
        state.showCombined()
        state.show(Tab.HOLDINGS)
        render("combined-holdings", state)
        render("combined-menu", state, click = Offset(200f, 28f))
        state.show(Tab.TRADES)
        render("combined-trades", state)
        failing = true
        state.refresh()
        state.show(Tab.HOLDINGS)
        render("combined-partial", state)
        state.switchTo(state.accounts.first { it.broker == Broker.KIS })
        render("failed-collapsed", state)
        render("failed-opened", state, click = Offset(100f, 312f))
        assertFalse(state.isCollapsed(Market.KR, empty = true))
        state.toggle(Market.KR, empty = true)
        failing = false
        state.connect(Credentials(Server.REAL, "access", "secret", Broker.UPBIT))
        state.show(Tab.HOLDINGS)
        render("upbit-holdings", state, click = Offset(200f, 28f))
        state.show(Tab.TRADES)
        render("upbit-trades", state)
        state.connect(Credentials(Server.REAL, "access", "secret", Broker.BITHUMB))
        state.show(Tab.HOLDINGS)
        render("bithumb-holdings", state, click = Offset(200f, 28f))
        state.showCombined()
        state.show(Tab.HOLDINGS)
        render("combined-exchanges", state)
        state.startAdding()
        render("add-account", state)
        render("add-upbit-account", state, click = SELECT, then = Offset(590f, 610f))
        render("add-bithumb-account", state, click = SELECT, then = Offset(590f, 646f))
        render("add-kis-account", state, click = SELECT, then = Offset(590f, 358f))
    }

    @Test
    fun pensionsSurviveReload() = withCipher { cipher ->
        val file = Files.createTempDirectory("whybuy").resolve("nested/pensions.json")
        val pensions = listOf(
            PensionAccount("우리은행", LocalDate(2026, 12, 1), listOf(PensionProduct("a", "정기예금", 1_000_000, 1_050_000, Market.US))),
        )
        assertEquals(emptyList(), FilePensionStore(file, cipher).load())
        FilePensionStore(file, cipher).save(pensions)
        assertEquals(pensions, FilePensionStore(file, cipher).load())
        // 시장을 고르지 않던 버전의 파일도 읽는다.
        file.writeText("""[{"institution":"우리은행","asOf":"2026-12-01","products":[{"id":"a","name":"예금","invested":1,"value":2}]}]""")
        assertEquals(null, FilePensionStore(file, cipher).load().single().products.single().market)
    }

    @Test
    fun rendersPension() {
        val memos = object : MemoStore {
            override fun load() = emptyList<Memo>()
            override fun save(memos: List<Memo>) = Unit
        }
        val today = LocalDate(2026, 12, 26)
        val sample = SampleAccountSource(today)
        val state = AppState(
            CoroutineScope(Dispatchers.Unconfined), SessionCredentialStore(), memos,
            {
                object : AccountSource by sample {
                    override val markets = listOf(Market.KR, Market.US)
                    override suspend fun accountNumber() = "1234567811"
                }
            },
            { today },
            screenshotReader = object : ScreenshotReader {
                override suspend fun read() = listOf(
                    listOf(
                        TextBox("정기예금 1년", 0.05, 0.10, 0.40, 0.12), TextBox("10,300,000원", 0.70, 0.10, 0.95, 0.12),
                        TextBox("+300,000원 (3.00%)", 0.60, 0.13, 0.95, 0.15),
                        TextBox("현금성자산", 0.05, 0.20, 0.40, 0.22), TextBox("120,000원", 0.70, 0.20, 0.95, 0.22),
                    ),
                )
            },
        )
        state.start()
        render("connect-irp", state, click = SELECT, then = Offset(590f, 682f))
        state.connect(Credentials(Server.REAL, "key", "secret"))
        state.savePension(PensionAccount("신한은행", today, listOf(PensionProduct("c", "정기예금 6개월", 500_000, 507_500))))
        state.savePension(
            PensionAccount(
                "우리은행", LocalDate(2026, 12, 1),
                listOf(
                    PensionProduct("a", "정기예금 1년", 10_000_000, 10_240_000),
                    PensionProduct("b", "TIGER 미국S&P500", 6_000_000, 5_870_000),
                ),
            ),
        )
        state.selected = state.target(state.domestic.valueOrNull!!.holdings.first())
        render("irp-holdings", state)
        render("irp-menu", state, click = Offset(200f, 28f))
        render("irp-delete", state, click = Offset(1140f, 28f))
        state.startEditing()
        render("irp-edit", state)
        render("irp-screenshot", state, click = Offset(590f, 209f))
        state.cancelEditing()
        state.showCombined()
        render("combined-irp", state)
    }

    private val backup = Backup(
        LocalDate(2026, 12, 26), memos,
        listOf(PensionAccount("우리은행", LocalDate(2026, 12, 1), listOf(PensionProduct("a", "정기예금", 1_000_000, 1_050_000)))),
    )

    @Test
    fun backupOpensOnlyWithItsPassword() {
        val bytes = BackupCodec.encode(backup, "비밀번호 1234")
        assertEquals(backup, BackupCodec.decode(bytes, "비밀번호 1234"))
        // macOS가 자모로 나눠 넘긴 한글도 같은 암호다.
        assertEquals(backup, BackupCodec.decode(bytes, Normalizer.normalize("비밀번호 1234", Normalizer.Form.NFD)))
        assertFalse("이유" in bytes.decodeToString())
        assertFailsWith<IllegalStateException> { BackupCodec.decode(bytes, "비밀번호 1235") }
        val damaged = bytes.copyOf().also { it[it.lastIndex] = (it.last() + 1).toByte() }
        assertFailsWith<IllegalStateException> { BackupCodec.decode(damaged, "비밀번호 1234") }
    }

    @Test
    fun rejectsFileThatIsNotBackup() {
        val bytes = BackupCodec.encode(backup, "비밀번호 1234")
        for (other in listOf(ByteArray(0), "[]".encodeToByteArray(), ByteArray(500), bytes.copyOf(30))) {
            val error = assertFailsWith<IllegalStateException> { BackupCodec.decode(other, "비밀번호 1234") }
            assertTrue("백업 파일이 아니거나" in error.message.orEmpty())
        }
    }

    @Test
    fun replacingFileLeavesNoTemporaryFile() {
        val file = Files.createTempDirectory("whybuy").resolve("backup.whybuy")
        file.replaceBytes(byteArrayOf(1))
        file.replaceBytes(byteArrayOf(2))
        assertEquals(listOf<Byte>(2), file.readBytes().toList())
        assertEquals(listOf(file), Files.list(file.parent).use { it.toList() })
    }

    @Test
    fun rendersBackup() {
        val store = object : MemoStore {
            override fun load() = memos
            override fun save(memos: List<Memo>) = Unit
        }
        val files = object : BackupFiles {
            override suspend fun save(backup: Backup, password: String): String? = null
            override suspend fun choose(): BackupFile? = null
        }
        val state = AppState(
            CoroutineScope(Dispatchers.Unconfined), SessionCredentialStore(), store,
            { error("사용하지 않음") }, { LocalDate(2026, 12, 26) }, backupFiles = files,
        )
        state.start()
        render("connect-backup", state)
        state.openBackup(BackupTab.RESTORE)
        render("backup-restore", state)
        state.closeBackup()
        state.savePension(backup.pensions.single())
        render("backup-menu", state)
        state.openBackup(BackupTab.SAVE)
        render("backup-save", state)
    }

    /** 파일을 고르고 암호를 적어 복원하기까지 화면에서 눌러 본다. */
    @OptIn(InternalComposeUiApi::class)
    @Test
    fun restoresThroughDialog() {
        var saved = listOf(memos.single().copy(text = "지금 이유"))
        val store = object : MemoStore {
            override fun load() = saved
            override fun save(memos: List<Memo>) { saved = memos }
        }
        val files = object : BackupFiles {
            override suspend fun save(backup: Backup, password: String): String? = null
            override suspend fun choose() = object : BackupFile {
                override val name = "왜샀지-백업-2026-12-26.whybuy"
                override suspend fun open(password: String) = if (password == "secret12") backup else error("암호가 맞지 않습니다.")
            }
        }
        val state = AppState(
            CoroutineScope(Dispatchers.Unconfined), SessionCredentialStore(), store,
            { error("사용하지 않음") }, { LocalDate(2026, 12, 26) }, backupFiles = files,
        )
        state.start()
        state.openBackup(BackupTab.RESTORE)
        val scene = ImageComposeScene(1180, 780, Density(1f)) { App(state) }
        var time = 0L
        fun shoot(name: String) {
            repeat(9) { time += 100_000_000L; scene.render(time) }
            File("build/screens").apply { mkdirs() }.resolve("$name.png")
                .writeBytes(scene.render(time).encodeToData(EncodedImageFormat.PNG)!!.bytes)
        }
        fun click(y: Float, x: Float = 590f) {
            scene.sendPointerEvent(PointerEventType.Press, Offset(x, y))
            scene.sendPointerEvent(PointerEventType.Release, Offset(x, y))
        }
        fun type(text: String) = text.forEach { letter ->
            val event = java.awt.event.KeyEvent(
                Container(), java.awt.event.KeyEvent.KEY_TYPED, 0, 0, java.awt.event.KeyEvent.VK_UNDEFINED, letter,
            )
            scene.sendKeyEvent(KeyEvent(Key.Unknown, KeyEventType.Unknown, letter.code, nativeEvent = event))
        }
        try {
            shoot("restore-choose")
            click(444f)
            shoot("restore-password")
            click(458f)
            type("secret")
            shoot("restore-password")
            click(514f)
            shoot("restore-wrong-password")
            assertEquals("지금 이유", saved.single().text)
            click(438f)
            type("12")
            shoot("restore-wrong-password")
            click(494f)
            shoot("restore-compare")
            click(496f, x = 600f)
            shoot("restore-replace")
            click(548f)
            shoot("restore-done")
            assertEquals(backup.memos, saved)
            assertEquals("우리은행", state.session?.pension?.institution)
        } finally {
            scene.close()
        }
    }

    private fun render(name: String, state: AppState, click: Offset? = null, then: Offset? = null, openUri: (String) -> Unit = {}, lock: AppLock? = null, update: UpdateCheck? = null) {
        val browser = object : UriHandler {
            override fun openUri(uri: String) = openUri(uri)
        }
        val scene = ImageComposeScene(1180, 780, Density(1f)) {
            CompositionLocalProvider(LocalUriHandler provides browser) { App(state, lock, update) }
        }
        try {
            scene.render(0)
            listOfNotNull(click, then).forEachIndexed { index, position ->
                scene.sendPointerEvent(PointerEventType.Press, position)
                scene.sendPointerEvent(PointerEventType.Release, position)
                // 메뉴가 다 펼쳐진 다음에 눌러야 항목이 제자리에 있다.
                for (frame in 1..9) scene.render(index * 1_000_000_000L + frame * 100_000_000L)
            }
            val image = scene.render(2_000_000_000)
            File("build/screens").apply { mkdirs() }.resolve("$name.png")
                .writeBytes(image.encodeToData(EncodedImageFormat.PNG)!!.bytes)
        } finally {
            scene.close()
        }
    }

    private companion object {
        /** 연결 화면의 증권사 선택 상자. */
        val SELECT = Offset(590f, 276f)
    }
}
