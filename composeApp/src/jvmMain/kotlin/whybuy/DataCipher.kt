package whybuy

import com.sun.jna.platform.win32.Crypt32Util
import com.sun.jna.platform.win32.Win32Exception
import com.sun.jna.platform.win32.WinCrypt.CRYPTPROTECT_UI_FORBIDDEN
import java.nio.file.Path
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.io.path.exists
import kotlin.io.path.readBytes

/** 메모와 IRP 파일을 암호화한다. */
interface DataCipher {
    fun encrypt(plain: ByteArray): ByteArray
    /** 풀 수 없으면 이유를 담은 예외를 던진다. */
    fun decrypt(encrypted: ByteArray): ByteArray
    /** 키체인이 허용 여부를 묻는 동안 화면이 멈추지 않도록, 다른 스레드에서 미리 불러 둔다. */
    fun prepare() = Unit
}

/** 암호화할 방법이 없는 운영체제에서는 null이다. */
fun defaultDataCipher(): DataCipher? = when {
    isMac -> KeychainCipher("app.whybuy.desktop.data-key$devSuffix")
    isWindows -> WindowsDataCipher
    else -> null
}

/** 무작위로 만든 AES-256 키를 키체인에 두고, 그 키로 암호화한다. */
class KeychainCipher(private val service: String) : DataCipher {
    private var cached: SecretKeySpec? = null

    override fun prepare() {
        savedKey()
    }

    override fun encrypt(plain: ByteArray): ByteArray {
        val nonce = ByteArray(NONCE_BYTES).also(SecureRandom()::nextBytes)
        return nonce + cipher(Cipher.ENCRYPT_MODE, savedKey() ?: createKey(), nonce).doFinal(plain)
    }

    override fun decrypt(encrypted: ByteArray): ByteArray {
        // 여기서 새 키를 만들면 안 된다. 키가 없어진 것과 파일이 깨진 것을 구별할 수 없게 된다.
        val key = savedKey() ?: error("암호화 키가 키체인에 없습니다.")
        if (encrypted.size < NONCE_BYTES) error(UNREADABLE)
        return try {
            cipher(Cipher.DECRYPT_MODE, key, encrypted.copyOf(NONCE_BYTES))
                .doFinal(encrypted, NONCE_BYTES, encrypted.size - NONCE_BYTES)
        } catch (e: GeneralSecurityException) {
            throw IllegalStateException(UNREADABLE, e)
        }
    }

    @Synchronized
    private fun savedKey(): SecretKeySpec? = cached
        ?: MacKeychain.read(service, MacKeychainStore.ACCOUNT)?.let { SecretKeySpec(it, "AES") }?.also { cached = it }

    /** 키체인에 실제로 남은 것을 확인한 키만 쓴다. 저장되지 않은 키로 암호화하면 다시 풀 수 없다. */
    @Synchronized
    private fun createKey(): SecretKeySpec {
        MacKeychain.add(service, MacKeychainStore.ACCOUNT, ByteArray(KEY_BYTES).also(SecureRandom()::nextBytes))
        return savedKey() ?: error("암호화 키를 키체인에 저장하지 못했습니다.")
    }

    private fun cipher(mode: Int, key: SecretKeySpec, nonce: ByteArray) =
        Cipher.getInstance("AES/GCM/NoPadding").apply { init(mode, key, GCMParameterSpec(TAG_BITS, nonce)) }

    private companion object {
        const val KEY_BYTES = 32
        const val NONCE_BYTES = 12
        const val TAG_BITS = 128
    }
}

/** 키와 마찬가지로 데이터 보호 기능(DPAPI)을 쓴다. 같은 Windows 계정으로만 풀 수 있다. */
object WindowsDataCipher : DataCipher {
    override fun encrypt(plain: ByteArray): ByteArray =
        Crypt32Util.cryptProtectData(plain, null, CRYPTPROTECT_UI_FORBIDDEN, "WhyBuy", null)

    override fun decrypt(encrypted: ByteArray): ByteArray = try {
        Crypt32Util.cryptUnprotectData(encrypted, null, CRYPTPROTECT_UI_FORBIDDEN, null)
    } catch (e: Win32Exception) {
        throw IllegalStateException(UNREADABLE, e)
    }
}

private const val UNREADABLE = "암호화된 내용을 풀 수 없습니다. 파일이 깨졌거나 다른 컴퓨터에서 만든 파일입니다."

/** 암호화한 파일의 맨 앞에 붙는 표시. 이것이 없으면 암호화하지 않던 버전이 만든 JSON이다. */
private val HEADER = "WHYBUY-ENCRYPTED-1\n".encodeToByteArray()

/** 글을 암호화해 파일 하나에 보관한다. */
internal class EncryptedFile(private val file: Path, private val cipher: DataCipher?) {
    /** 파일이 없으면 null. 암호화하지 않은 예전 파일이면 [parse]로 읽힌 뒤에 암호화한 파일로 바꾼다. */
    fun <T> read(parse: (String) -> T): T? {
        if (!file.exists()) return null
        val bytes = file.readBytes()
        if (!bytes.startsWith(HEADER)) {
            val text = bytes.decodeToString()
            // 바꾸지 못해도 읽은 내용은 보여주고, 다음에 다시 시도한다.
            return parse(text).also { if (cipher != null) runCatching { write(text) } }
        }
        val cipher = cipher ?: error("이 운영체제에서는 암호화된 파일을 읽을 수 없습니다.")
        return parse(cipher.decrypt(bytes.copyOfRange(HEADER.size, bytes.size)).decodeToString())
    }

    fun write(text: String) {
        val plain = text.encodeToByteArray()
        file.replaceBytes(if (cipher == null) plain else HEADER + cipher.encrypt(plain))
    }

    private fun ByteArray.startsWith(prefix: ByteArray) =
        size >= prefix.size && copyOf(prefix.size).contentEquals(prefix)
}
