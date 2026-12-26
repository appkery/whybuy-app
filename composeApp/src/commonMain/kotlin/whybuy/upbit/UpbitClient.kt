package whybuy.upbit

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import kotlin.io.encoding.Base64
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

/** 업비트에서 호출할 수 있는 API 전체 목록. 조회 API만 있으며 주문과 출금 API는 넣지 않는다. */
enum class UpbitReadApi(val path: String, val signed: Boolean, val gapMillis: Long) {
    // 시세 API는 초당 10회, 계좌 API는 초당 30회까지 받는다.
    MARKETS("/v1/market/all", signed = false, gapMillis = 110),
    TICKERS("/v1/ticker/all", signed = false, gapMillis = 110),
    BALANCES("/v1/accounts", signed = true, gapMillis = 40),
    CLOSED_ORDERS("/v1/orders/closed", signed = true, gapMillis = 40),
    ORDER("/v1/order", signed = true, gapMillis = 40),
}

class UpbitException(val code: String?, message: String) : Exception(message)

class UpbitClient(private val http: HttpClient, private val credentials: Credentials) {
    private val mutex = Mutex()

    suspend fun list(api: UpbitReadApi, query: Map<String, String> = emptyMap()): List<JsonObject> =
        (fetch(api, query) as? JsonArray)?.filterIsInstance<JsonObject>() ?: throw unreadable()

    suspend fun single(api: UpbitReadApi, query: Map<String, String>): JsonObject =
        fetch(api, query) as? JsonObject ?: throw unreadable()

    /** 요청을 한 줄로 세워 초당 호출 수 제한을 지킨다. */
    private suspend fun fetch(api: UpbitReadApi, query: Map<String, String>): JsonElement {
        var waitedForLimit = false
        while (true) {
            val (status, json) = mutex.withLock {
                delay(api.gapMillis)
                send(api, query)
            }
            if (status == TOO_MANY_REQUESTS && !waitedForLimit) {
                waitedForLimit = true
                delay(1_000)
                continue
            }
            if (status < 400) return json ?: throw unreadable()
            val error = (json as? JsonObject)?.get("error") as? JsonObject
            val code = error?.text("name")?.ifBlank { null }
            val message = error?.text("message")?.ifBlank { null } ?: "업비트 서버 오류 (HTTP $status)"
            throw UpbitException(code, listOfNotNull(message, hint(status, code)).joinToString("\n"))
        }
    }

    private suspend fun send(api: UpbitReadApi, query: Map<String, String>): Pair<Int, JsonElement?> {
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
            throw UpbitException(null, "업비트 서버에 연결하지 못했습니다. 인터넷 연결을 확인한 뒤 다시 시도하세요.")
        }
        return response.status.value to runCatching { Json.parseToJsonElement(text) }.getOrNull()
    }

    /** 요청마다 새로 서명한다. query_hash는 URL 인코딩을 하지 않은 쿼리로, 보내는 순서 그대로 계산한다. */
    @OptIn(ExperimentalUuidApi::class)
    private fun token(query: Map<String, String>): String {
        val claims = buildMap {
            put("access_key", credentials.appKey)
            put("nonce", Uuid.random().toString())
            if (query.isNotEmpty()) {
                val raw = query.entries.joinToString("&") { (name, value) -> "$name=$value" }
                put("query_hash", sha512(raw.encodeToByteArray()).toHexString())
                put("query_hash_alg", "SHA512")
            }
        }
        val body = encode("""{"alg":"HS512","typ":"JWT"}""".encodeToByteArray()) + "." +
            encode(JsonObject(claims.mapValues { JsonPrimitive(it.value) }).toString().encodeToByteArray())
        return body + "." + encode(hmacSha512(credentials.secretKey.encodeToByteArray(), body.encodeToByteArray()))
    }

    private fun encode(data: ByteArray) =
        Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode(data)

    private fun unreadable() = UpbitException(null, "업비트 서버의 응답을 읽지 못했습니다.")

    private companion object {
        const val BASE_URL = "https://api.upbit.com"
        const val TOO_MANY_REQUESTS = 429

        fun hint(status: Int, code: String?) = when (code) {
            "invalid_access_key", "jwt_verification" -> "Access Key와 Secret Key를 확인하세요."
            "expired_access_key" -> "업비트에서 키를 새로 발급받아 다시 연결하세요."
            "no_authorization_ip" -> "업비트 Open API 관리에서 이 컴퓨터의 공인 IP를 키에 등록하세요."
            "out_of_scope" -> "업비트 Open API 관리에서 키에 자산조회와 주문조회 권한이 있는지 확인하세요."
            else -> if (status == TOO_MANY_REQUESTS || status == 418) "요청이 많아 잠시 막혔습니다. 잠시 후 새로고침하세요." else null
        }
    }
}
