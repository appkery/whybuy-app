package whybuy.db

import io.ktor.client.HttpClient
import io.ktor.client.request.forms.FormDataContent
import io.ktor.client.request.header
import io.ktor.client.request.setBody
import io.ktor.client.request.url
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import io.ktor.http.parameters
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import whybuy.Credentials
import whybuy.broker.BrokerClient
import whybuy.broker.BrokerException
import whybuy.broker.KeyGates
import whybuy.broker.Pages
import whybuy.broker.Reply
import whybuy.broker.saysDone
import whybuy.text

/** DB증권에서 호출할 수 있는 API 전체 목록. 조회 API만 있으며 주문 API는 넣지 않는다. */
enum class DbReadApi(val path: String, val gapMillis: Long) {
    BALANCE("/api/v1/trading/kr-stock/inquiry/balance", 550),
    DEPOSIT("/api/v1/trading/kr-stock/inquiry/acnt-deposit", 1_050),
    TRADES("/api/v1/trading/kr-stock/inquiry/trading-history", 550),
    US_BALANCE("/api/v1/trading/overseas-stock/inquiry/balance-margin", 350),
    US_TRADES("/api/v1/trading/overseas-stock/inquiry/trading-history", 550),
}

/** 실전투자와 모의투자는 주소가 같고 키로 갈린다. 키는 계좌마다 따로 나와 계좌번호를 보내지 않는다. */
class DbClient(http: HttpClient, credentials: Credentials, gates: KeyGates) : BrokerClient(http, credentials, gates) {

    suspend fun fetch(api: DbReadApi, input: Map<String, JsonElement> = emptyMap(), maxPages: Int = 20): Pages {
        val payload = JsonObject(mapOf("In" to JsonObject(input))).toString()
        val bodies = mutableListOf<JsonObject>()
        var key: String? = null
        while (true) {
            val reply = call(api.path, api.gapMillis, ::failureOf) { token ->
                method = HttpMethod.Post
                url(BASE_URL + api.path)
                header("authorization", "Bearer $token")
                header("cont_yn", if (key == null) "N" else "Y")
                header("cont_key", key.orEmpty())
                setBody(TextContent(payload, ContentType.Application.Json))
            }
            bodies += reply.json
            if (reply.headers["cont_yn"]?.trim() != "Y") return Pages(bodies, truncated = false)
            val next = reply.headers["cont_key"].orEmpty()
            if (bodies.size >= maxPages || next == key) return Pages(bodies, truncated = true)
            key = next
        }
    }

    override suspend fun issueToken(): String {
        val reply = send {
            method = HttpMethod.Post
            url("$BASE_URL/oauth2/token")
            setBody(FormDataContent(parameters {
                append("grant_type", "client_credentials")
                append("appkey", credentials.appKey)
                append("appsecretkey", credentials.secretKey)
                append("scope", "oob")
            }))
        }
        val token = reply.json.text("access_token")
        if (reply.status >= 400 || token.isBlank()) {
            val message = reply.json.text("rsp_msg").ifBlank { reply.json.text("error_description") }
            throw failure(reply.json.text("rsp_cd"), message, reply.status, "App Key와 App Secret을 확인하세요.")
        }
        return token
    }

    private fun failureOf(reply: Reply): BrokerException? {
        val code = reply.json.text("rsp_cd")
        val message = reply.json.text("rsp_msg")
        mockKeyFailure(message)?.let { return it }
        return if (reply.status < 400 && (code == "00000" || saysDone(message))) null
        else failure(code, message, reply.status)
    }

    override fun isExpired(reply: Reply, error: BrokerException) =
        reply.status == 401 || error.code in setOf("IGW00121", "IGW00123")

    override fun isLimited(reply: Reply, error: BrokerException) = reply.status == 429 || error.code == "IGW00201"

    private companion object {
        const val BASE_URL = "https://openapi.dbsec.co.kr:8443"
    }
}
