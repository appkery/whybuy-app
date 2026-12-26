package whybuy.kiwoom

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.content.TextContent
import io.ktor.http.withCharset
import io.ktor.utils.io.charsets.Charsets
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import whybuy.Credentials

/** 이 앱이 호출할 수 있는 API 전체 목록. 조회 API만 있으며 주문 API는 넣지 않는다. */
enum class ReadApi(val id: String, val path: String) {
    ACCOUNT_NUMBER("ka00001", "/api/dostk/acnt"),
    DOMESTIC_DEPOSIT("kt00001", "/api/dostk/acnt"),
    DOMESTIC_BALANCE("kt00018", "/api/dostk/acnt"),
    DOMESTIC_TRANSACTIONS("kt00015", "/api/dostk/acnt"),
    US_BALANCE("ust21070", "/api/us/acnt"),
    US_DEPOSIT("ust21120", "/api/us/acnt"),
    US_TRANSACTIONS("ust21100", "/api/us/acnt"),
}

class KiwoomException(val code: Int?, message: String) : Exception(message)

class Pages(val bodies: List<JsonObject>, val truncated: Boolean) {
    val first get() = bodies.first()
    fun rows(name: String): List<JsonObject> =
        bodies.flatMap { (it[name] as? JsonArray).orEmpty() }.filterIsInstance<JsonObject>()
}

class KiwoomClient(
    private val http: HttpClient,
    private val credentials: Credentials,
    private val requestGapMillis: Long = 250,
) {
    private val mutex = Mutex()
    private var token: String? = null

    /** 요청을 한 줄로 세워 유량 제한을 지키고, 연속조회 키를 따라 [maxPages]까지 읽는다. */
    suspend fun fetch(api: ReadApi, body: Map<String, String> = emptyMap(), maxPages: Int = 20): Pages =
        mutex.withLock {
            val bodies = mutableListOf<JsonObject>()
            var nextKey: String? = null
            while (true) {
                val (json, following) = fetchPage(api, body, nextKey)
                bodies += json
                nextKey = following
                if (nextKey == null || bodies.size >= maxPages) break
            }
            Pages(bodies, truncated = nextKey != null)
        }

    private suspend fun fetchPage(
        api: ReadApi,
        body: Map<String, String>,
        nextKey: String?,
    ): Pair<JsonObject, String?> {
        var renewedToken = false
        var waitedForLimit = false
        while (true) {
            val accessToken = token ?: issueToken().also { token = it }
            val response = send(api.path, body) {
                put("api-id", api.id)
                put("authorization", "Bearer $accessToken")
                if (nextKey != null) {
                    put("cont-yn", "Y")
                    put("next-key", nextKey)
                }
            }
            val error = response.error()
            if (error == null) {
                val more = response.http.headers["cont-yn"] == "Y"
                return response.json to response.http.headers["next-key"].takeIf { more && !it.isNullOrBlank() }
            }
            when {
                (response.http.status.value == 401 || error.code == INVALID_TOKEN) && !renewedToken -> {
                    renewedToken = true
                    token = null
                }
                (response.http.status.value == 429 || error.code in RATE_LIMITED) && !waitedForLimit -> {
                    waitedForLimit = true
                    delay(requestGapMillis * 5)
                }
                else -> throw error
            }
        }
    }

    private suspend fun issueToken(): String {
        val response = send(
            "/oauth2/token",
            mapOf(
                "grant_type" to "client_credentials",
                "appkey" to credentials.appKey,
                "secretkey" to credentials.secretKey,
            ),
        )
        response.error()?.let { throw it }
        return response.json.text("token").ifBlank { throw KiwoomException(null, "접근토큰을 받지 못했습니다.") }
    }

    private class Reply(val http: HttpResponse, val json: JsonObject) {
        fun error(): KiwoomException? {
            // 업무 오류도 HTTP 200으로 오고, 실제 코드가 메시지 안에 "[8005:...]"로 들어오기도 한다.
            val returnCode = json.text("return_code").toIntOrNull()
            if (http.status.value < 400 && (returnCode == null || returnCode == 0)) return null
            val message = json.text("return_msg")
            val code = CODE_IN_MESSAGE.find(message)?.groupValues?.get(1)?.toInt() ?: returnCode
            return KiwoomException(code, describe(code, message.ifBlank { "키움 서버 오류 (HTTP ${http.status.value})" }))
        }
    }

    private suspend fun send(
        path: String,
        body: Map<String, String>,
        headers: MutableMap<String, String>.() -> Unit = {},
    ): Reply {
        delay(requestGapMillis)
        val payload = JsonObject(body.mapValues { JsonPrimitive(it.value) }).toString()
        val response: HttpResponse
        val text: String
        try {
            response = http.post(credentials.server.baseUrl + path) {
                buildMap(headers).forEach { (name, value) -> header(name, value) }
                setBody(TextContent(payload, ContentType.Application.Json.withCharset(Charsets.UTF_8)))
            }
            text = response.bodyAsText()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw KiwoomException(null, "키움 서버에 연결하지 못했습니다. 인터넷 연결을 확인한 뒤 다시 시도하세요.")
        }
        val json = runCatching { Json.parseToJsonElement(text) as JsonObject }.getOrElse {
            throw KiwoomException(null, "키움 서버의 응답을 읽지 못했습니다. (HTTP ${response.status.value})")
        }
        return Reply(response, json)
    }

    private companion object {
        const val INVALID_TOKEN = 8005
        val RATE_LIMITED = 1700..1702
        val CODE_IN_MESSAGE = Regex("""\[(\d{4})[:\]]""")

        fun describe(code: Int?, message: String): String {
            val hint = when (code) {
                8001, 8002, 8020 -> "App Key와 Secret Key를 다시 확인하세요."
                8030, 8031 -> "실전투자용 키인지 모의투자용 키인지 확인하세요."
                8010, 8040, 8050, 8103 -> "키움 REST API 사이트에 이 컴퓨터의 IP가 등록되어 있는지 확인하세요."
                8104 -> "실전투자 키로 연결하면 볼 수 있습니다."
                in RATE_LIMITED -> "잠시 후 새로고침하세요."
                else -> null
            }
            return listOfNotNull(message, hint).joinToString("\n")
        }
    }
}

internal fun JsonObject.text(name: String): String =
    (this[name] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()

/** "-00000000196888", "56,900", "275.2400", "" 형식을 모두 읽는다. */
internal fun JsonObject.number(name: String): Double =
    text(name).replace(",", "").toDoubleOrNull() ?: 0.0
