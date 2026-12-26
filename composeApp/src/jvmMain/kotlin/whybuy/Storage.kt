package whybuy

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

private val osName = System.getProperty("os.name").orEmpty()

fun appDataDirectory(): Path {
    val home = Path.of(System.getProperty("user.home"))
    return when {
        osName.startsWith("Mac") -> home.resolve("Library/Application Support/WhyBuy")
        osName.startsWith("Windows") -> Path.of(System.getenv("APPDATA") ?: "$home").resolve("WhyBuy")
        else -> home.resolve(".local/share/whybuy")
    }
}

/**
 * 개발 중에는 공용 java 실행 파일로 돌아가므로 다른 자바 프로그램도 같은 앱으로 취급된다.
 * 배포한 앱의 키와 섞이지 않게 항목을 나눈다.
 */
fun defaultCredentialStore(): CredentialStore {
    if (!osName.startsWith("Mac")) return SessionCredentialStore()
    val packaged = System.getProperty("jpackage.app-path") != null
    return MacKeychainStore(
        service = if (packaged) "app.whybuy.desktop.credentials" else "app.whybuy.desktop.credentials.dev",
        legacy = LegacyKeychainItem("app.whybuy.desktop.kiwoom"),
    )
}

class FileMemoStore(private val file: Path) : MemoStore {
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }

    override fun load(): List<Memo> =
        if (file.exists()) json.decodeFromString(file.readText()) else emptyList()

    override fun save(memos: List<Memo>) = file.replaceText(json.encodeToString(memos))
}

class FilePensionStore(private val file: Path) : PensionStore {
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }

    override fun load(): List<PensionAccount> =
        if (file.exists()) json.decodeFromString(file.readText()) else emptyList()

    override fun save(accounts: List<PensionAccount>) = file.replaceText(json.encodeToString(accounts))
}

/** 쓰는 도중 앱이 꺼져도 기존 파일이 깨지지 않도록 임시 파일을 만든 뒤 바꿔치기한다. */
private fun Path.replaceText(text: String) {
    parent.createDirectories()
    val temporary = resolveSibling("$fileName.tmp")
    temporary.writeText(text)
    Files.move(temporary, this, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
}

fun defaultAuthenticator(): Authenticator? = if (osName.startsWith("Mac")) MacAuthenticator else null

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
    override val persistent = false
    override suspend fun load() = accounts
    override suspend fun save(accounts: List<SavedAccount>) { this.accounts = accounts }
}
