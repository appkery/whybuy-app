package whybuy.bithumb

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import kotlin.io.encoding.Base64
import kotlin.time.Clock
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import whybuy.Credentials
import whybuy.text
import whybuy.upbit.hmacSha256
import whybuy.upbit.sha512

/** 빗썸에서 호출할 수 있는 API 전체 목록. 조회 API만 있으며 주문과 출금 API는 넣지 않는다. */
enum class BithumbReadApi(val path: String, val signed: Boolean) {
    MARKETS("/v1/market/all", signed = false),
    TICKERS("/v1/ticker", signed = false),
    BALANCES("/v1/accounts", signed = true),
    CLOSED_ORDERS("/v2/orders/history", signed = true),
    ORDER("/v1/order", signed = true),
}

class BithumbException(val code: String?, message: String) : Exception(message)

class BithumbClient(private val http: HttpClient, private val credentials: Credentials) {
    private val mutex = Mutex()

    suspend fun list(api: BithumbReadApi, query: Map<String, String> = emptyMap()): List<JsonObject> =
        (fetch(api, query) as? JsonArray)?.filterIsInstance<JsonObject>() ?: throw unreadable()

    suspend fun single(api: BithumbReadApi, query: Map<String, String>): JsonObject =
        fetch(api, query) as? JsonObject ?: throw unreadable()

    /** 요청을 한 줄로 세워 초당 호출 수 제한을 지킨다. */
    private suspend fun fetch(api: BithumbReadApi, query: Map<String, String>): JsonElement {
        var waitedForLimit = false
        while (true) {
            val (status, json) = mutex.withLock {
                delay(GAP_MILLIS)
                send(api, query)
            }
            if (status == TOO_MANY_REQUESTS && !waitedForLimit) {
                waitedForLimit = true
                delay(1_000)
                continue
            }
            // 빗썸은 오류를 HTTP 200으로 보내기도 한다.
            val error = (json as? JsonObject)?.get("error") as? JsonObject
            if (status < 400 && error == null) return json ?: throw unreadable()
            val code = error?.text("name")?.ifBlank { null }
            val reason = error?.text("message")?.ifBlank { null } ?: code ?: "HTTP $status"
            throw BithumbException(code, listOfNotNull("빗썸 오류: $reason", hint(status, code)).joinToString("\n"))
        }
    }

    private suspend fun send(api: BithumbReadApi, query: Map<String, String>): Pair<Int, JsonElement?> {
        val response: HttpResponse
        val text: String
        try {
            response = http.get(BASE_URL + api.path) {
                query.forEach { (name, value) -> parameter(name, value) }
                if (api.signed) header("Authorization", "Bearer ${token(query)}")
            }
            text = response.bodyAsText()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw BithumbException(null, "빗썸 서버에 연결하지 못했습니다. 인터넷 연결을 확인한 뒤 다시 시도하세요.")
        }
        return response.status.value to runCatching { Json.parseToJsonElement(text) }.getOrNull()
    }

    /** 요청마다 새로 서명한다. 업비트와 달리 HS256을 쓰고 밀리초 단위 timestamp가 필요하다. */
    @OptIn(ExperimentalUuidApi::class)
    private fun token(query: Map<String, String>): String {
        val claims = buildMap {
            put("access_key", JsonPrimitive(credentials.appKey))
            put("nonce", JsonPrimitive(Uuid.random().toString()))
            put("timestamp", JsonPrimitive(Clock.System.now().toEpochMilliseconds()))
            if (query.isNotEmpty()) {
                val raw = query.entries.joinToString("&") { (name, value) -> "$name=$value" }
                put("query_hash", JsonPrimitive(sha512(raw.encodeToByteArray()).toHexString()))
                put("query_hash_alg", JsonPrimitive("SHA512"))
            }
        }
        val body = encode("""{"alg":"HS256","typ":"JWT"}""".encodeToByteArray()) + "." +
            encode(JsonObject(claims).toString().encodeToByteArray())
        return body + "." + encode(hmacSha256(credentials.secretKey.encodeToByteArray(), body.encodeToByteArray()))
    }

    private fun encode(data: ByteArray) =
        Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode(data)

    private fun unreadable() = BithumbException(null, "빗썸 서버의 응답을 읽지 못했습니다.")

    private companion object {
        const val BASE_URL = "https://api.bithumb.com"
        const val TOO_MANY_REQUESTS = 429
        /** 계좌 API는 초당 140회, 시세 API는 초당 150회까지 받는다. */
        const val GAP_MILLIS = 10L

        fun hint(status: Int, code: String?) = when (code) {
            "invalid_access_key", "invalid_jwt", "jwt_verification" -> "Access Key와 Secret Key를 확인하세요."
            "expired_jwt" -> "이 컴퓨터의 시계가 맞는지 확인하세요."
            "NotAllowIP" -> "빗썸 API 관리에서 이 컴퓨터의 공인 IP를 키에 등록하세요."
            "out_of_scope" -> "빗썸 API 관리에서 키에 자산조회와 주문조회 권한이 있는지 확인하세요."
            else -> if (status == TOO_MANY_REQUESTS) "요청이 많아 잠시 막혔습니다. 잠시 후 새로고침하세요." else null
        }
    }
}
