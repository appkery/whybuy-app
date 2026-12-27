package whybuy

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import com.sun.jna.NativeLong
import com.sun.jna.Pointer
import com.sun.jna.ptr.PointerByReference
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.decodeFromJsonElement

/**
 * macOS 키체인에 키를 보관한다.
 *
 * `security` 명령을 거치지 않고 이 프로세스가 직접 항목을 만든다. 그래야 macOS가 만든 앱(왜샀지)만
 * 묻지 않고 읽게 하고, 다른 프로그램이 읽으려 하면 사용자에게 허용 여부를 묻는다.
 */
class MacKeychainStore(
    private val service: String,
    private val legacy: LegacyKeychainItem? = null,
) : CredentialStore {
    override val location = "이 Mac의 키체인"

    override suspend fun load(): List<SavedAccount> = withContext(Dispatchers.IO) {
        MacKeychain.read(service, ACCOUNT)?.let(::decode) ?: migrate()
    }

    override suspend fun save(accounts: List<SavedAccount>) = withContext(Dispatchers.IO) {
        write(accounts)
        legacy?.delete()
        Unit
    }

    /** 모든 계좌를 한 항목에 담는다. 계좌가 늘어도 macOS가 허용 여부를 한 번만 묻는다. */
    private fun write(accounts: List<SavedAccount>) {
        // 기존 항목을 고치면 예전 접근 권한이 그대로 남으므로, 지우고 새로 만든다.
        val previous = MacKeychain.read(service, ACCOUNT)
        MacKeychain.delete(service, ACCOUNT)
        if (accounts.isEmpty()) return
        try {
            MacKeychain.add(service, ACCOUNT, Json.encodeToString(accounts).encodeToByteArray())
        } catch (e: Exception) {
            // 새 목록을 넣지 못하면 다른 계좌의 키까지 잃지 않도록 되돌린다.
            previous?.let { runCatching { MacKeychain.add(service, ACCOUNT, it) } }
            throw e
        }
    }

    /** 예전 버전이 저장한 키를 옮긴다. 새 항목을 만든 뒤에만 예전 항목을 지운다. */
    private fun migrate(): List<SavedAccount> {
        val accounts = legacy?.read()?.let(::decode) ?: return emptyList()
        write(accounts)
        legacy.delete()
        return accounts
    }

    /** 계좌를 하나만 저장하던 버전은 목록이 아니라 키 하나를 그대로 저장했다. */
    private fun decode(bytes: ByteArray): List<SavedAccount> = runCatching {
        val json = Json.parseToJsonElement(bytes.decodeToString().trim())
        if (json is JsonArray) Json.decodeFromJsonElement<List<SavedAccount>>(json)
        else listOf(SavedAccount(Json.decodeFromJsonElement<Credentials>(json)))
    }.getOrElse { throw CorruptCredentialsException("키체인에 저장된 키를 읽지 못했습니다. 키를 다시 입력하세요.") }

    companion object {
        const val ACCOUNT = "default"
    }
}

/** 첫 버전이 `security` 명령으로 만든 항목. 모든 프로그램이 같은 명령으로 읽을 수 있어 더는 쓰지 않는다. */
class LegacyKeychainItem(private val service: String) {
    fun read(): ByteArray? = security("find-generic-password", "-w")

    fun delete() {
        security("delete-generic-password")
    }

    private fun security(command: String, vararg options: String): ByteArray? {
        val process = ProcessBuilder(
            "/usr/bin/security", command, "-s", service, "-a", MacKeychainStore.ACCOUNT, *options,
        ).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        process.outputStream.close()
        val output = process.inputStream.readBytes()
        if (!process.waitFor(30, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            error("macOS 키체인이 응답하지 않습니다.")
        }
        return when (process.exitValue()) {
            0 -> output
            44 -> null
            else -> error("이전 버전이 저장한 키를 처리하지 못했습니다. (코드 ${process.exitValue()})")
        }
    }
}

internal object MacKeychain {
    private const val NOT_FOUND = -25300
    private const val USER_CANCELED = -128
    private const val AUTH_FAILED = -25293

    private val security = Native.load("Security", SecurityLibrary::class.java)
    private val core = Native.load("CoreFoundation", CoreFoundationLibrary::class.java)
    private val securitySymbols = NativeLibrary.getInstance("Security")
    private val coreSymbols = NativeLibrary.getInstance("CoreFoundation")

    fun read(service: String, account: String): ByteArray? = query(service, account) { query ->
        core.CFDictionarySetValue(query, constant("kSecReturnData"), coreConstant("kCFBooleanTrue"))
        val result = PointerByReference()
        val status = security.SecItemCopyMatching(query, result)
        if (status == NOT_FOUND) return@query null
        check(status, "키체인에서 키를 읽지")
        val data = result.value
        try {
            core.CFDataGetBytePtr(data).getByteArray(0, core.CFDataGetLength(data).toInt())
        } finally {
            core.CFRelease(data)
        }
    }

    fun add(service: String, account: String, secret: ByteArray) = query(service, account) { item ->
        val data = core.CFDataCreate(null, secret, NativeLong(secret.size.toLong()))
        try {
            core.CFDictionarySetValue(item, constant("kSecValueData"), data)
            check(security.SecItemAdd(item, null), "키체인에 키를 저장하지")
        } finally {
            core.CFRelease(data)
        }
    }

    fun delete(service: String, account: String) = query(service, account) { query ->
        val status = security.SecItemDelete(query)
        if (status != NOT_FOUND) check(status, "키체인에서 키를 지우지")
    }

    private fun check(status: Int, action: String) {
        if (status == 0) return
        val reason = when (status) {
            USER_CANCELED, AUTH_FAILED -> "키체인 접근이 허용되지 않았습니다."
            else -> "코드 $status"
        }
        error("macOS $action 못했습니다. ($reason)")
    }

    private fun <T> query(service: String, account: String, block: (Pointer) -> T): T {
        val dictionary = core.CFDictionaryCreateMutable(
            null, NativeLong(0),
            coreSymbols.getGlobalVariableAddress("kCFTypeDictionaryKeyCallBacks"),
            coreSymbols.getGlobalVariableAddress("kCFTypeDictionaryValueCallBacks"),
        )
        try {
            core.CFDictionarySetValue(dictionary, constant("kSecClass"), constant("kSecClassGenericPassword"))
            putString(dictionary, "kSecAttrService", service)
            putString(dictionary, "kSecAttrAccount", account)
            return block(dictionary)
        } finally {
            core.CFRelease(dictionary)
        }
    }

    private fun putString(dictionary: Pointer, key: String, value: String) {
        val string = core.CFStringCreateWithCharacters(null, value.toCharArray(), NativeLong(value.length.toLong()))
        core.CFDictionarySetValue(dictionary, constant(key), string)
        core.CFRelease(string) // 사전이 따로 보관하므로 여기서 놓아도 된다.
    }

    private fun constant(name: String): Pointer = securitySymbols.getGlobalVariableAddress(name).getPointer(0)
    private fun coreConstant(name: String): Pointer = coreSymbols.getGlobalVariableAddress(name).getPointer(0)
}

@Suppress("FunctionName")
internal interface SecurityLibrary : Library {
    fun SecItemAdd(attributes: Pointer, result: PointerByReference?): Int
    fun SecItemCopyMatching(query: Pointer, result: PointerByReference): Int
    fun SecItemDelete(query: Pointer): Int
}

@Suppress("FunctionName")
internal interface CoreFoundationLibrary : Library {
    fun CFStringCreateWithCharacters(allocator: Pointer?, characters: CharArray, length: NativeLong): Pointer
    fun CFDataCreate(allocator: Pointer?, bytes: ByteArray, length: NativeLong): Pointer
    fun CFDataGetLength(data: Pointer): NativeLong
    fun CFDataGetBytePtr(data: Pointer): Pointer
    fun CFDictionaryCreateMutable(
        allocator: Pointer?, capacity: NativeLong, keyCallbacks: Pointer, valueCallbacks: Pointer,
    ): Pointer
    fun CFDictionarySetValue(dictionary: Pointer, key: Pointer, value: Pointer)
    fun CFRelease(reference: Pointer)
}
