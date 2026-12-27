package whybuy

import com.sun.jna.platform.win32.Crypt32Util
import com.sun.jna.platform.win32.Win32Exception
import com.sun.jna.platform.win32.WinCrypt.CRYPTPROTECT_UI_FORBIDDEN
import java.nio.file.Path
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.readBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/**
 * Windows의 데이터 보호 기능(DPAPI)으로 암호화해 파일에 보관한다. 같은 Windows 계정으로만 풀 수 있다.
 *
 * 자격 증명 관리자는 한 항목이 2,560바이트까지라 여러 계좌를 담지 못해 쓰지 않는다.
 */
class WindowsCredentialStore(private val file: Path) : CredentialStore {
    override val location = "이 PC의 암호화된 파일"

    override suspend fun load(): List<SavedAccount> = withContext(Dispatchers.IO) {
        if (!file.exists()) return@withContext emptyList()
        val encrypted = file.readBytes()
        try {
            Json.decodeFromString(
                Crypt32Util.cryptUnprotectData(encrypted, null, CRYPTPROTECT_UI_FORBIDDEN, null).decodeToString(),
            )
        } catch (e: Win32Exception) {
            throw unreadable()
        } catch (e: IllegalArgumentException) {
            throw unreadable()
        }
    }

    override suspend fun save(accounts: List<SavedAccount>) = withContext(Dispatchers.IO) {
        if (accounts.isEmpty()) {
            file.deleteIfExists()
        } else {
            val plain = Json.encodeToString(accounts).encodeToByteArray()
            file.replaceBytes(Crypt32Util.cryptProtectData(plain, null, CRYPTPROTECT_UI_FORBIDDEN, "WhyBuy", null))
        }
        Unit
    }

    /** 다른 PC에서 복사했거나 관리자가 Windows 암호를 초기화하면 풀 수 없다. */
    private fun unreadable() = CorruptCredentialsException("저장된 키를 읽지 못했습니다. 키를 다시 입력하세요.")
}
