package whybuy

import java.awt.FileDialog
import java.awt.Frame
import java.nio.file.Path
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.text.Normalizer
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

private const val EXTENSION = "whybuy"

/** 운영체제의 파일 창으로 백업 파일을 고른다. */
object DesktopBackupFiles : BackupFiles {
    override suspend fun save(backup: Backup, password: String): String? {
        val path = withContext(Dispatchers.Main) {
            chooseFile("백업 파일 저장", FileDialog.SAVE, "왜샀지-백업-${backup.createdOn}.$EXTENSION")
        } ?: return null
        withContext(Dispatchers.IO) {
            val bytes = BackupCodec.encode(backup, password)
            try {
                path.replaceBytes(bytes)
            } catch (e: Exception) {
                throw IllegalStateException("백업 파일을 저장하지 못했습니다. ${e.message.orEmpty()}", e)
            }
        }
        return path.name
    }

    override suspend fun choose(): BackupFile? {
        // Windows는 이 이름을 거르는 조건으로 쓴다. macOS에서는 모든 파일을 보여준다.
        val path = withContext(Dispatchers.Main) {
            chooseFile("백업 파일 고르기", FileDialog.LOAD, if (isWindows) "*.$EXTENSION" else null)
        } ?: return null
        return object : BackupFile {
            override val name = path.name
            override suspend fun open(password: String) = withContext(Dispatchers.IO) {
                val bytes = try {
                    path.readBytes()
                } catch (e: Exception) {
                    throw IllegalStateException("백업 파일을 읽지 못했습니다. ${e.message.orEmpty()}", e)
                }
                BackupCodec.decode(bytes, password)
            }
        }
    }

    private fun chooseFile(title: String, mode: Int, name: String?): Path? {
        val dialog = FileDialog(null as Frame?, title, mode)
        dialog.file = name
        dialog.isVisible = true
        return dialog.files.firstOrNull()?.toPath().also { dialog.dispose() }
    }
}

/**
 * 백업 파일의 형식. 표시, 솔트, 논스, 암호문을 차례로 잇는다.
 * 키체인이나 DPAPI의 키는 이 컴퓨터를 벗어날 수 없어, 암호에서 만든 키로 AES-256-GCM 암호화한다.
 * 숫자나 방식을 바꾸면 이미 만든 백업을 열 수 없으므로, 바꿀 때는 [HEADER]의 번호를 올리고 1번도 계속 읽는다.
 */
internal object BackupCodec {
    private val HEADER = "WHYBUY-BACKUP-1\n".encodeToByteArray()
    private const val SALT_BYTES = 16
    private const val NONCE_BYTES = 12
    private const val TAG_BITS = 128
    private const val KEY_BITS = 256
    private const val ITERATIONS = 600_000

    private val json = Json { ignoreUnknownKeys = true }

    fun encode(backup: Backup, password: String): ByteArray {
        val random = SecureRandom()
        val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
        val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
        val plain = json.encodeToString(backup).encodeToByteArray()
        return HEADER + salt + nonce + cipher(Cipher.ENCRYPT_MODE, password, salt, nonce).doFinal(plain)
    }

    fun decode(bytes: ByteArray, password: String): Backup {
        val body = HEADER.size + SALT_BYTES + NONCE_BYTES
        check(bytes.size > body && bytes.copyOf(HEADER.size).contentEquals(HEADER)) {
            "왜샀지 백업 파일이 아니거나 이 버전에서 열 수 없는 파일입니다."
        }
        val salt = bytes.copyOfRange(HEADER.size, HEADER.size + SALT_BYTES)
        val nonce = bytes.copyOfRange(HEADER.size + SALT_BYTES, body)
        return try {
            val plain = cipher(Cipher.DECRYPT_MODE, password, salt, nonce).doFinal(bytes, body, bytes.size - body)
            json.decodeFromString<Backup>(plain.decodeToString())
        } catch (e: GeneralSecurityException) {
            throw IllegalStateException("암호가 맞지 않거나 파일이 깨졌습니다.", e)
        } catch (e: SerializationException) {
            throw IllegalStateException("이 버전에서 읽을 수 없는 백업입니다. 앱을 새 버전으로 바꿔 보세요.", e)
        }
    }

    private fun cipher(mode: Int, password: String, salt: ByteArray, nonce: ByteArray): Cipher {
        // 운영체제마다 한글을 자모로 나누는 방식이 달라도 같은 암호가 되게 한다.
        val characters = Normalizer.normalize(password, Normalizer.Form.NFC).toCharArray()
        val spec = PBEKeySpec(characters, salt, ITERATIONS, KEY_BITS)
        val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        return Cipher.getInstance("AES/GCM/NoPadding")
            .apply { init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce)) }
    }
}
