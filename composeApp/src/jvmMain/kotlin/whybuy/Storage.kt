package whybuy

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

private val osName = System.getProperty("os.name").orEmpty()
internal val isMac = osName.startsWith("Mac")
internal val isWindows = osName.startsWith("Windows")

fun appDataDirectory(): Path {
    val home = Path.of(System.getProperty("user.home"))
    return when {
        isMac -> home.resolve("Library/Application Support/WhyBuy")
        isWindows -> Path.of(System.getenv("APPDATA") ?: "$home").resolve("WhyBuy")
        else -> home.resolve(".local/share/whybuy")
    }
}

/**
 * 개발 중에는 공용 java 실행 파일로 돌아가므로 다른 자바 프로그램도 같은 앱으로 취급된다.
 * 배포한 앱의 키, 메모, IRP와 섞이지 않게 키체인 항목과 파일 이름에 붙여 나눈다.
 */
internal val devSuffix = if (System.getProperty("jpackage.app-path") != null) "" else ".dev"

/** 설치한 앱의 버전. 설치 파일을 만들 때 `packageVersion`이 들어가고, 개발 실행이면 null이다. */
internal val installedVersion: String? = System.getProperty("jpackage.app-version")

fun defaultCredentialStore(): CredentialStore = when {
    isMac -> MacKeychainStore(
        service = "app.whybuy.desktop.credentials$devSuffix",
        legacy = LegacyKeychainItem("app.whybuy.desktop.kiwoom"),
    )
    isWindows -> WindowsCredentialStore(appDataDirectory().resolve("credentials$devSuffix.bin"))
    else -> SessionCredentialStore()
}

private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }

class FileMemoStore(file: Path, cipher: DataCipher?) : MemoStore {
    private val file = EncryptedFile(file, cipher)

    override fun load(): List<Memo> = file.read { json.decodeFromString<List<Memo>>(it) }.orEmpty()

    override fun save(memos: List<Memo>) = file.write(json.encodeToString(memos))
}

class FilePensionStore(file: Path, cipher: DataCipher?) : PensionStore {
    private val file = EncryptedFile(file, cipher)

    override fun load(): List<PensionAccount> = file.read { json.decodeFromString<List<PensionAccount>>(it) }.orEmpty()

    override fun save(accounts: List<PensionAccount>) = file.write(json.encodeToString(accounts))
}

/** 쓰는 도중 앱이 꺼져도 기존 파일이 깨지지 않도록 임시 파일을 만든 뒤 바꿔치기한다. */
internal fun Path.replaceBytes(bytes: ByteArray) {
    // Windows에서 USB의 맨 위 폴더(E:\)는 이미 있어도 만들려고 하면 실패한다.
    if (!parent.exists()) parent.createDirectories()
    val temporary = resolveSibling("$fileName.tmp")
    try {
        temporary.writeBytes(bytes)
        Files.move(temporary, this, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    } finally {
        temporary.deleteIfExists()
    }
}

fun defaultAuthenticator(): Authenticator? = when {
    isMac -> MacAuthenticator
    isWindows -> WindowsAuthenticator
    else -> null
}

@Serializable
private data class Settings(val lock: Boolean = false)

class FileLockStore(private val file: Path) : LockStore {
    /** 파일이 깨졌으면 켜 두었던 것으로 본다. 잠금이 말없이 풀리는 것보다 낫다. */
    override fun load(): Boolean = file.exists() &&
        runCatching { Json.decodeFromString<Settings>(file.readText()).lock }.getOrDefault(true)

    override fun save(enabled: Boolean) {
        file.parent.createDirectories()
        file.writeText(Json.encodeToString(Settings(enabled)))
    }
}

/** 안전한 저장소를 아직 연결하지 않은 운영체제용. 키를 디스크에 남기지 않는다. */
class SessionCredentialStore : CredentialStore {
    private var accounts = emptyList<SavedAccount>()
    override val location = null
    override suspend fun load() = accounts
    override suspend fun save(accounts: List<SavedAccount>) { this.accounts = accounts }
}
