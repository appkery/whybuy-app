package whybuy.nh

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.setBody
import io.ktor.client.request.url
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import whybuy.Credentials
import whybuy.Server
import whybuy.broker.BrokerClient
import whybuy.broker.BrokerException
import whybuy.broker.KeyGates
import whybuy.broker.Pages
import whybuy.broker.Reply
import whybuy.broker.saysDone
import whybuy.text

/** NH투자증권에서 호출할 수 있는 API 전체 목록. 조회 API만 있으며 주문 API는 넣지 않는다. */
enum class NhReadApi(val path: String) {
    ACCOUNTS("/n2/acctinfo"),
    BALANCE("/krstock/inquiry/v1/balance"),
    TRADES("/common/inquiry/v1/totalTransaction"),
    US_BALANCE("/gbstock/inquiry/v1/balance"),
    US_TRADES("/gbstock/inquiry/v1/dailyTransaction"),
}

class NhClient(http: HttpClient, credentials: Credentials, gates: KeyGates) : BrokerClient(http, credentials, gates) {

    suspend fun fetch(api: NhReadApi, input: Map<String, String> = emptyMap(), maxPages: Int = 20): Pages {
        // 계좌 목록은 모의투자 계좌도 실전 서버에서만 알려준다.
        val host = if (api == NhReadApi.ACCOUNTS || credentials.server == Server.REAL) LIVE_URL else MOCK_URL
        val payload = JsonObject(mapOf("Input_0" to JsonObject(input.mapValues { JsonPrimitive(it.value) }))).toString()
        val bodies = mutableListOf<JsonObject>()
        var key: String? = null
        while (true) {
            // 초당 호출 수는 API를 가리지 않고 키 하나로 센다.
            val reply = call("all", 250, ::failureOf) { token ->
                method = HttpMethod.Post
                url(host + api.path)
                header("authorization", "Bearer $token")
                key?.let {
                    header("cts", it)
                    header("cts_flag", "Y")
                }
                setBody(TextContent(payload, ContentType.Application.Json))
            }
            bodies += reply.json
            val next = reply.headers["cts"].orEmpty()
            // 헤더 없이 응답 코드로만 다음 쪽이 있다고 알리는 API도 있다.
            val more = next.isNotBlank() && when (reply.headers["cts_flag"]?.trim()) {
                "Y" -> true
                null, "" -> reply.json.text("rsp_cd") in setOf("00165", "00218", "XA109")
                else -> false
            }
            if (!more) return Pages(bodies, truncated = false)
            if (bodies.size >= maxPages || next == key) return Pages(bodies, truncated = true)
            key = next
        }
    }

    /** 모의투자도 토큰은 실전 서버에서 받는다. */
    override suspend fun issueToken(): String {
        val reply = send {
            method = HttpMethod.Post
            url("$LIVE_URL/oauth2/token")
            parameter("appkey", credentials.appKey)
            parameter("appsecretkey", credentials.secretKey)
            parameter("grant_type", "client_credentials")
            parameter("scope", "oob")
            setBody(TextContent("", ContentType.Application.FormUrlEncoded))
        }
        val token = reply.json.text("access_token")
        if (reply.status >= 400 || token.isBlank()) {
            throw failure(codeOf(reply), messageOf(reply), reply.status, "App Key와 App Secret을 확인하세요.")
        }
        return token
    }

    private fun codeOf(reply: Reply) = reply.json.text("rsp_cd").ifBlank { reply.json.text("error_code") }
    private fun messageOf(reply: Reply) = reply.json.text("rsp_msg").ifBlank { reply.json.text("error_description") }

    /** 정상 코드가 여러 개라 코드로 판단하지 않는다. 자료가 있거나 조회를 마쳤다는 메시지면 성공이다. */
    private fun failureOf(reply: Reply): BrokerException? {
        val answered = reply.json.keys.any { it.startsWith("Output_") } || saysDone(messageOf(reply))
        return if (reply.status < 400 && answered) null else failure(codeOf(reply), messageOf(reply), reply.status)
    }

    override fun isExpired(reply: Reply, error: BrokerException) =
        reply.status == 401 || error.code == "IGW40043" || "유효하지 않은 token" in error.message.orEmpty()

    override fun isLimited(reply: Reply, error: BrokerException) = reply.status == 429 || error.code == "IGW42902"

    private companion object {
        const val LIVE_URL = "https://api.nhplug.com:8443"
        const val MOCK_URL = "https://moapi.nhplug.com:8443"
    }
}
