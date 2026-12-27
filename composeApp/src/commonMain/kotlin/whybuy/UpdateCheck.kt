package whybuy

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import kotlin.time.Duration.Companion.hours
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** 설치 파일을 받는 페이지. 응답에 담긴 주소 대신 늘 이 주소를 연다. */
const val RELEASE_PAGE = "https://github.com/appkery/whybuy-app/releases/latest"
private const val LATEST_RELEASE = "https://api.github.com/repos/appkery/whybuy-app/releases/latest"

/** GitHub에 공개된 가장 새 릴리스의 태그. 초안과 시험판은 GitHub가 빼고 준다. */
suspend fun latestReleaseTag(http: HttpClient): String {
    val response = http.get(LATEST_RELEASE) { header("Accept", "application/vnd.github+json") }
    check(response.status.value == 200) { "HTTP ${response.status.value}" }
    return (Json.parseToJsonElement(response.bodyAsText()) as JsonObject).text("tag_name")
}

/** 새 버전이 나왔는지 확인해 알린다. 내려받거나 설치하지는 않는다. */
class UpdateCheck(
    /** 지금 쓰는 버전. 설치한 앱이 아니면 null이고, 확인하지 않는다. */
    val current: String?,
    private val latestTag: suspend () -> String,
) {
    /** 알릴 새 버전. 없거나 이미 닫았으면 null이다. */
    var available by mutableStateOf<String?>(null); private set
    private var dismissed: String? = null

    /** 앱을 며칠씩 켜 두어도 알 수 있게 되풀이해 확인한다. */
    suspend fun watch() {
        while (current != null) {
            check()
            delay(INTERVAL)
        }
    }

    /** 확인하지 못해도 앱을 쓰는 데 지장이 없으므로 오류를 보여주지 않는다. */
    suspend fun check() {
        val installed = current?.let(::versionNumbers) ?: return
        val latest = try {
            latestTag().removePrefix("v")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return
        }
        val numbers = versionNumbers(latest) ?: return
        available = latest.takeIf { it != dismissed && isNewer(numbers, installed) }
    }

    /** 앱을 다시 켜거나 더 새로운 버전이 나올 때까지 알리지 않는다. */
    fun dismiss() {
        dismissed = available
        available = null
    }

    companion object {
        val INTERVAL = 6.hours
    }
}

/** "1.10.0"을 숫자로 나눈다. 다른 형식이면 null이다. */
private fun versionNumbers(version: String): List<Int>? =
    version.split('.').map { part -> part.toIntOrNull()?.takeIf { it >= 0 } ?: return null }

private fun isNewer(latest: List<Int>, installed: List<Int>): Boolean {
    for (i in 0 until maxOf(latest.size, installed.size)) {
        val difference = latest.getOrElse(i) { 0 } - installed.getOrElse(i) { 0 }
        if (difference != 0) return difference > 0
    }
    return false
}
