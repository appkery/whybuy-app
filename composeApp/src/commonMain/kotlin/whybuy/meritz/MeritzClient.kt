package whybuy.meritz

import io.ktor.client.HttpClient
import io.ktor.client.request.forms.FormDataContent
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.setBody
import io.ktor.client.request.url
import io.ktor.http.HttpMethod
import io.ktor.http.parameters
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import whybuy.Credentials
import whybuy.broker.BrokerClient
import whybuy.broker.BrokerException
import whybuy.broker.KeyGates
import whybuy.broker.Pages
import whybuy.broker.Reply
import whybuy.text

/** 메리츠증권에서 호출할 수 있는 API 전체 목록. 조회 API만 있으며 주문 API는 넣지 않는다. */
enum class MeritzReadApi(val path: String) {
    DEPOSIT("/accounts/v1/me/deposit"),
    HOLDINGS("/accounts/v1/me/holdings"),
    TRANSACTIONS("/accounts/v1/me/transactions"),
    US_HOLDINGS("/accounts/v1/me/overseas/holdings"),
    US_CASH("/accounts/v1/me/overseas/currencies"),
    US_TRADES("/trading/v1/overseas/orders/history"),
}

/** 토큰이 계좌와 짝지어져 있어 계좌번호를 보내지 않는다. [macAddress]는 증권사가 반드시 요구하는 12자리 값이다. */
class MeritzClient(
    http: HttpClient,
    credentials: Credentials,
    gates: KeyGates,
    private val macAddress: String,
) : BrokerClient(http, credentials, gates) {

    suspend fun fetch(api: MeritzReadApi, query: Map<String, String> = emptyMap(), maxPages: Int = 20): Pages {
        val bodies = mutableListOf<JsonObject>()
        var key: String? = null
        while (true) {
            val reply = call("all", 100, ::failureOf) { token ->
                method = HttpMethod.Get
                url(BASE_URL + api.path)
                query.forEach { (name, value) -> parameter(name, value) }
                key?.let {
                    parameter("tr_cont", "1")
                    parameter("tr_cont_key", it)
                }
                header("authorization", "Bearer $token")
                header("mac_address", macAddress)
            }
            bodies += reply.json
            if (reply.json.text("tr_cont") != "1") return Pages(bodies, truncated = false)
            // 공백까지 그대로 돌려줘야 한다.
            val next = (reply.json["tr_cont_key"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            if (bodies.size >= maxPages || next.isBlank() || next == key) return Pages(bodies, truncated = true)
            key = next
        }
    }

    override suspend fun issueToken(): String {
        val reply = send {
            method = HttpMethod.Post
            url("$BASE_URL/oauth2/token")
            setBody(FormDataContent(parameters {
                append("grant_type", "client_credentials")
                append("client_id", credentials.appKey)
                append("client_secret", credentials.secretKey)
                append("scope", "login")
            }))
        }
        val token = reply.json.text("access_token")
        if (reply.status >= 400 || token.isBlank()) {
            val message = reply.json.text("rsp_msg").ifBlank { reply.json.text("error_description") }
            throw failure(reply.json.text("rsp_cd"), message, reply.status, "App Key와 App Secret을 확인하세요.")
        }
        return token
    }

    /** 업무 오류도 HTTP 500으로 온다. */
    private fun failureOf(reply: Reply): BrokerException? {
        val code = reply.json.text("rsp_cd")
        if (reply.status < 400 && code in DONE) return null
        val message = listOf(reply.json.text("rsp_msg"), reply.json.text("rsp_sub_msg")).filter { it.isNotEmpty() }
        return failure(code, message.joinToString(" "), reply.status)
    }

    override fun isExpired(reply: Reply, error: BrokerException) =
        reply.status == 401 || error.code in setOf("EGW00121", "EGW00123")

    override fun isLimited(reply: Reply, error: BrokerException) =
        reply.status == 429 || error.code in setOf("EGW00200", "EGW00201")

    private companion object {
        const val BASE_URL = "https://openapi.imeritz.com:9443"
        /** 완료, 다음 쪽 있음, 자료 없음. */
        val DONE = setOf("0000", "5762", "5766", "5820", "5822")
    }
}
