package whybuy.kb

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.setBody
import io.ktor.client.request.url
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import whybuy.Credentials
import whybuy.broker.BrokerClient
import whybuy.broker.BrokerException
import whybuy.broker.KeyGates
import whybuy.broker.Pages
import whybuy.broker.Reply
import whybuy.broker.saysEmpty
import whybuy.text

/** KB증권에서 호출할 수 있는 API 전체 목록. 조회 API만 있으며 주문 API는 넣지 않는다. */
enum class KbReadApi(val id: String) {
    DEPOSIT("ssqm0004"),
    BALANCE("ssqm2952"),
    TRANSACTIONS("swqa2301"),
    US_BALANCE("spqm2226"),
    US_CASH("skqm3350"),
    US_TRADES("spqm2204"),
}

/** 키가 계좌와 짝지어져 있어 계좌번호를 보내지 않는다. */
class KbClient(http: HttpClient, credentials: Credentials, gates: KeyGates) : BrokerClient(http, credentials, gates) {

    suspend fun fetch(api: KbReadApi, input: Map<String, String> = emptyMap(), maxPages: Int = 20): Pages {
        val bodies = mutableListOf<JsonObject>()
        var fields = input
        while (true) {
            val payload = envelope(fields)
            val reply = call("all", 350, ::failureOf) { token ->
                method = HttpMethod.Post
                url("$BASE_URL/api/v1/${api.id}")
                header("appKey", credentials.appKey)
                header("Authorization", "bearer $token")
                setBody(TextContent(payload, ContentType.Application.Json))
            }
            val body = reply.json["dataBody"] as? JsonObject ?: JsonObject(emptyMap())
            // 같은 쪽이 다시 오면 더하지 않고 멈춘다.
            if (body == bodies.lastOrNull()) return Pages(bodies, truncated = true)
            bodies += body
            val next = (body["nxt_key"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            if ("nxt_key" !in input || next.isBlank()) return Pages(bodies, truncated = false)
            if (bodies.size >= maxPages || next == fields["nxt_key"]) return Pages(bodies, truncated = true)
            fields = input + ("nxt_key" to next)
        }
    }

    private fun envelope(body: Map<String, String>) = JsonObject(
        mapOf(
            "dataHeader" to JsonObject(mapOf("ipAddr" to JsonPrimitive(""), "macAddr" to JsonPrimitive(""))),
            "dataBody" to JsonObject(body.mapValues { JsonPrimitive(it.value) }),
        ),
    ).toString()

    override suspend fun issueToken(): String {
        val payload = envelope(
            mapOf("appKey" to credentials.appKey, "appSecret" to credentials.secretKey, "grantType" to "client_credentials"),
        )
        val reply = send {
            method = HttpMethod.Post
            url("$BASE_URL/oauth2/token")
            setBody(TextContent(payload, ContentType.Application.Json))
        }
        failureOf(reply)?.let { throw BrokerException(it.code, "${it.message}\nApp Key와 App Secret을 확인하세요.") }
        return requireToken((reply.json["dataBody"] as? JsonObject)?.text("access_token").orEmpty())
    }

    /** 오류도 HTTP 200으로 올 수 있어 머리말의 처리 결과를 본다. */
    private fun failureOf(reply: Reply): BrokerException? {
        val header = reply.json["dataHeader"] as? JsonObject ?: JsonObject(emptyMap())
        val message = header.text("processMessage").ifBlank { header.text("resultMessage") }
        val done = header.text("resultCode") == "200" && (header.text("processFlag") == "A" || saysEmpty(message))
        return if (reply.status < 400 && done) null else failure(header.text("processCode"), message, reply.status)
    }

    // 만료를 알리는 코드가 명세에 없어 메시지로도 확인한다.
    override fun isExpired(reply: Reply, error: BrokerException) =
        reply.status == 401 || error.message.orEmpty().lowercase().let { "토큰" in it || "token" in it }

    override fun isLimited(reply: Reply, error: BrokerException) = reply.status == 429

    private companion object {
        const val BASE_URL = "https://developer.kbsec.com:32484"
    }
}
