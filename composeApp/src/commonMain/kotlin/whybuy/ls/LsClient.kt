package whybuy.ls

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
import kotlinx.serialization.json.JsonPrimitive
import whybuy.Credentials
import whybuy.broker.BrokerClient
import whybuy.broker.BrokerException
import whybuy.broker.KeyGates
import whybuy.broker.Pages
import whybuy.broker.Reply
import whybuy.broker.saysDone
import whybuy.text

/** LS증권에서 호출할 수 있는 API 전체 목록. 조회 API만 있으며 주문 API는 넣지 않는다. */
enum class LsReadApi(val id: String, val path: String, val gapMillis: Long, val input: String, val outputs: List<String>) {
    BALANCE("t0424", "/stock/accno", 550, "t0424InBlock", listOf("t0424OutBlock", "t0424OutBlock1")),
    DEPOSIT("CSPAQ12200", "/stock/accno", 1_050, "CSPAQ12200InBlock1", listOf("CSPAQ12200OutBlock2")),
    TRADES("CDPCQ04700", "/stock/accno", 1_050, "CDPCQ04700InBlock1", listOf("CDPCQ04700OutBlock3")),
    US_BALANCE("COSOQ00201", "/overseas-stock/accno", 1_050, "COSOQ00201InBlock1", listOf("COSOQ00201OutBlock2")),
}

/** 실전투자와 모의투자는 주소가 같고 키로 갈린다. 키는 계좌마다 따로 나와 계좌번호를 보내지 않는다. */
class LsClient(http: HttpClient, credentials: Credentials, gates: KeyGates) : BrokerClient(http, credentials, gates) {

    suspend fun fetch(api: LsReadApi, input: Map<String, JsonElement>, maxPages: Int = 20): Pages {
        val bodies = mutableListOf<JsonObject>()
        var key: String? = null
        var fields = input
        while (true) {
            val payload = JsonObject(mapOf(api.input to JsonObject(fields))).toString()
            val reply = call(api.id, api.gapMillis, { failureOf(it, api) }) { token ->
                method = HttpMethod.Post
                url(BASE_URL + api.path)
                header("authorization", "Bearer $token")
                header("tr_cd", api.id)
                header("tr_cont", if (key == null) "N" else "Y")
                header("tr_cont_key", key.orEmpty())
                setBody(TextContent(payload, ContentType.Application.Json))
            }
            bodies += reply.json
            // 국내 잔고는 다음 종목번호를 본문에 담아 이어 조회한다.
            val nextStock = if (api == LsReadApi.BALANCE) (reply.json["t0424OutBlock"] as? JsonObject)?.text("cts_expcode").orEmpty() else null
            val more = nextStock?.isNotEmpty() ?: (reply.headers["tr_cont"]?.trim() == "Y")
            if (!more) return Pages(bodies, truncated = false)
            val next = nextStock ?: reply.headers["tr_cont_key"].orEmpty()
            if (bodies.size >= maxPages || next == key) return Pages(bodies, truncated = true)
            key = next
            if (nextStock != null) fields = input + ("cts_expcode" to JsonPrimitive(nextStock))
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
            throw failure(reply.json.text("rsp_cd"), message, reply.status, "App Key와 App Secret Key를 확인하세요.")
        }
        return token
    }

    private fun failureOf(reply: Reply, api: LsReadApi): BrokerException? {
        val code = reply.json.text("rsp_cd")
        val message = reply.json.text("rsp_msg")
        mockKeyFailure(message)?.let { return it }
        val answered = api.outputs.any { it in reply.json } || code == "00000" || saysDone(message)
        return if (reply.status < 400 && answered) null else failure(code, message, reply.status)
    }

    override fun isExpired(reply: Reply, error: BrokerException) =
        reply.status == 401 || error.code in setOf("IGW00121", "IGW00123")

    override fun isLimited(reply: Reply, error: BrokerException) = reply.status == 429 || error.code == "IGW00201"

    private companion object {
        const val BASE_URL = "https://openapi.ls-sec.co.kr:8080"
    }
}
