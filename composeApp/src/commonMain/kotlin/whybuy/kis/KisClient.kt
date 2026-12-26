package whybuy.kis

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.content.TextContent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import whybuy.Credentials
import whybuy.Server
import whybuy.text

/** 한국투자증권에서 호출할 수 있는 API 전체 목록. 조회 API만 있으며 주문 API는 넣지 않는다. */
enum class KisReadApi(val realId: String, val mockId: String, val path: String, val contextSize: Int = 100) {
    DOMESTIC_BALANCE("TTTC8434R", "VTTC8434R", "/uapi/domestic-stock/v1/trading/inquire-balance"),
    DOMESTIC_ORDERABLE("TTTC8908R", "VTTC8908R", "/uapi/domestic-stock/v1/trading/inquire-psbl-order"),
    DOMESTIC_TRADES("TTTC0081R", "VTTC0081R", "/uapi/domestic-stock/v1/trading/inquire-daily-ccld"),
    DOMESTIC_OLD_TRADES("CTSC9215R", "VTSC9215R", "/uapi/domestic-stock/v1/trading/inquire-daily-ccld"),
    US_BALANCE("CTRP6504R", "VTRP6504R", "/uapi/overseas-stock/v1/trading/inquire-present-balance"),
    US_TRADES("TTTS3035R", "VTTS3035R", "/uapi/overseas-stock/v1/trading/inquire-ccnl", contextSize = 200),
}

class KisException(val code: String?, message: String) : Exception(message)

class KisPages(private val bodies: List<JsonObject>, val truncated: Boolean) {
    /** 같은 자리에 객체가 오기도 하고 배열이 오기도 한다. */
    fun rows(name: String): List<JsonObject> = bodies.flatMap {
        when (val output = it[name]) {
            is JsonArray -> output.filterIsInstance<JsonObject>()
            is JsonObject -> listOf(output)
            else -> emptyList()
        }
    }
}

/**
 * 접근토큰을 앱이 켜져 있는 동안 메모리에 둔다. 발급은 1분에 한 번만 되므로,
 * 계좌번호를 잘못 넣어 다시 연결할 때도 먼저 받은 토큰을 쓴다.
 */
class KisTokens {
    private val tokens = mutableMapOf<String, String>()
    operator fun get(credentials: Credentials) = tokens[key(credentials)]
    operator fun set(credentials: Credentials, token: String) { tokens[key(credentials)] = token }
    fun remove(credentials: Credentials) { tokens.remove(key(credentials)) }
    private fun key(credentials: Credentials) =
        "${credentials.server}:${credentials.appKey}:${credentials.secretKey}"
}

class KisClient(
    private val http: HttpClient,
    private val credentials: Credentials,
    private val tokens: KisTokens,
) {
    val server get() = credentials.server
    val accountNumber get() = credentials.account

    private val mutex = Mutex()
    // 모의투자는 초당 호출 수 제한이 훨씬 낮다.
    private val requestGapMillis = if (server == Server.MOCK) 1_100L else 350L
    private val baseUrl = when (server) {
        Server.REAL -> "https://openapi.koreainvestment.com:9443"
        Server.MOCK -> "https://openapivts.koreainvestment.com:29443"
    }

    /** 요청을 한 줄로 세워 유량 제한을 지키고, 연속조회 키를 따라 [maxPages]까지 읽는다. */
    suspend fun fetch(api: KisReadApi, query: Map<String, String>, maxPages: Int = 20): KisPages = mutex.withLock {
        val account = mapOf("CANO" to accountNumber.take(8), "ACNT_PRDT_CD" to accountNumber.drop(8))
        val bodies = mutableListOf<JsonObject>()
        var context: Map<String, String>? = null
        var more: Boolean
        while (true) {
            val reply = fetchPage(api, account + query + context.orEmpty(), next = context != null)
            bodies += reply.json
            more = reply.http.headers["tr_cont"]?.trim() in setOf("F", "M")
            if (!more || bodies.size >= maxPages) break
            context = listOf("fk", "nk").associate {
                val name = "ctx_area_$it${api.contextSize}"
                name.uppercase() to reply.json.text(name)
            }
        }
        KisPages(bodies, truncated = more)
    }

    private suspend fun fetchPage(api: KisReadApi, query: Map<String, String>, next: Boolean): Reply {
        var renewedToken = false
        var waitedForLimit = false
        while (true) {
            val token = tokens[credentials] ?: issueToken().also { tokens[credentials] = it }
            val reply = send {
                http.get(baseUrl + api.path) {
                    query.forEach { (name, value) -> parameter(name, value) }
                    header("authorization", "Bearer $token")
                    header("appkey", credentials.appKey)
                    header("appsecret", credentials.secretKey)
                    header("tr_id", if (server == Server.REAL) api.realId else api.mockId)
                    header("tr_cont", if (next) "N" else "")
                    header("custtype", "P")
                }
            }
            val error = reply.error() ?: return reply
            when {
                error.code in EXPIRED_TOKEN && !renewedToken -> {
                    renewedToken = true
                    tokens.remove(credentials)
                }
                error.code == RATE_LIMITED && !waitedForLimit -> {
                    waitedForLimit = true
                    delay(requestGapMillis * 3)
                }
                else -> throw error
            }
        }
    }

    private suspend fun issueToken(): String {
        val payload = JsonObject(
            mapOf(
                "grant_type" to JsonPrimitive("client_credentials"),
                "appkey" to JsonPrimitive(credentials.appKey),
                "appsecret" to JsonPrimitive(credentials.secretKey),
            ),
        ).toString()
        val reply = send {
            http.post("$baseUrl/oauth2/tokenP") { setBody(TextContent(payload, ContentType.Application.Json)) }
        }
        reply.error()?.let { throw it }
        return reply.json.text("access_token").ifBlank { throw KisException(null, "접근토큰을 받지 못했습니다.") }
    }

    private class Reply(val http: HttpResponse, val json: JsonObject) {
        fun error(): KisException? {
            // 토큰 발급 오류는 error_code로, 조회 오류는 msg_cd로 온다. 만료된 토큰도 HTTP 500으로 온다.
            val result = json.text("rt_cd")
            if (http.status.value < 400 && (result.isEmpty() || result == "0")) return null
            val code = json.text("error_code").ifBlank { json.text("msg_cd") }.ifBlank { null }
            val message = json.text("error_description").ifBlank { json.text("msg1") }
                .ifBlank { "한국투자증권 서버 오류 (HTTP ${http.status.value})" }
            return KisException(code, listOfNotNull(message, hint(code)).joinToString("\n"))
        }
    }

    private suspend fun send(request: suspend () -> HttpResponse): Reply {
        delay(requestGapMillis)
        val response: HttpResponse
        val text: String
        try {
            response = request()
            text = response.bodyAsText()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 원래 메시지에는 계좌번호가 든 주소가 섞일 수 있어 쓰지 않는다.
            throw KisException(null, "한국투자증권 서버에 연결하지 못했습니다. 인터넷 연결을 확인한 뒤 다시 시도하세요.")
        }
        val json = runCatching { Json.parseToJsonElement(text) as JsonObject }.getOrElse {
            throw KisException(null, "한국투자증권 서버의 응답을 읽지 못했습니다. (HTTP ${response.status.value})")
        }
        return Reply(response, json)
    }

    private companion object {
        val EXPIRED_TOKEN = setOf("EGW00121", "EGW00123")
        const val RATE_LIMITED = "EGW00201"

        fun hint(code: String?) = when (code) {
            "EGW00103", "EGW00105" -> "App Key와 App Secret, 실전투자용인지 모의투자용인지를 확인하세요."
            "EGW00133" -> "접근토큰은 1분에 한 번만 받을 수 있습니다. 1분 뒤에 다시 시도하세요."
            RATE_LIMITED -> "잠시 후 새로고침하세요."
            else -> null
        }
    }
}
