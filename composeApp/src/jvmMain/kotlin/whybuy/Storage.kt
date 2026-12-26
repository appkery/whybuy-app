package whybuy

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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

fun defaultCredentialStore(): CredentialStore =
    if (osName.startsWith("Mac")) MacKeychainStore() else SessionCredentialStore()

class FileMemoStore(private val file: Path) : MemoStore {
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }

    override fun load(): List<Memo> =
        if (file.exists()) json.decodeFromString(file.readText()) else emptyList()

    override fun save(memos: List<Memo>) {
        file.parent.createDirectories()
        // 쓰는 도중 앱이 꺼져도 기존 파일이 깨지지 않도록 임시 파일을 만든 뒤 바꿔치기한다.
        val temporary = file.resolveSibling("${file.fileName}.tmp")
        temporary.writeText(json.encodeToString(memos))
        Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }
}

/** 안전한 저장소를 아직 연결하지 않은 운영체제용. 키를 디스크에 남기지 않는다. */
class SessionCredentialStore : CredentialStore {
    private var credentials: Credentials? = null
    override val persistent = false
    override suspend fun load() = credentials
    override suspend fun save(credentials: Credentials) { this.credentials = credentials }
    override suspend fun clear() { credentials = null }
}

class MacKeychainStore(private val service: String = "app.whybuy.desktop.kiwoom") : CredentialStore {
    override val persistent = true

    override suspend fun load(): Credentials? {
        val result = security("find-generic-password", "-s", service, "-a", ACCOUNT, "-w")
        return when (result.exitCode) {
            0 -> runCatching { Json.decodeFromString<Credentials>(result.output.trim()) }
                .getOrElse { error("키체인에 저장된 키를 읽지 못했습니다. 키를 다시 입력하세요.") }
            NOT_FOUND -> null
            else -> error("macOS 키체인을 열지 못했습니다. (코드 ${result.exitCode})")
        }
    }

    override suspend fun save(credentials: Credentials) {
        // 인자로 넘기면 다른 프로세스가 ps로 볼 수 있으므로, 비밀 값은 표준 입력으로만 전달한다.
        val secret = Json.encodeToString(credentials).encodeToByteArray().toHexString()
        security("-i", input = "add-generic-password -U -s $service -a $ACCOUNT -X $secret\n")
        // 대화형 모드는 실패해도 종료 코드가 0일 수 있어 다시 읽어 확인한다.
        check(load() == credentials) { "키를 macOS 키체인에 저장하지 못했습니다." }
    }

    override suspend fun clear() {
        val result = security("delete-generic-password", "-s", service, "-a", ACCOUNT)
        check(result.exitCode == 0 || result.exitCode == NOT_FOUND) {
            "키체인에서 키를 지우지 못했습니다. (코드 ${result.exitCode})"
        }
    }

    private class Output(val exitCode: Int, val output: String)

    private suspend fun security(vararg arguments: String, input: String = ""): Output =
        withContext(Dispatchers.IO) {
            val process = ProcessBuilder("/usr/bin/security", *arguments)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start()
            process.outputStream.use { it.write(input.encodeToByteArray()) }
            val output = process.inputStream.bufferedReader().readText()
            if (!process.waitFor(30, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                error("macOS 키체인이 응답하지 않습니다.")
            }
            Output(process.exitValue(), output)
        }

    private companion object {
        const val ACCOUNT = "default"
        const val NOT_FOUND = 44
    }
}
