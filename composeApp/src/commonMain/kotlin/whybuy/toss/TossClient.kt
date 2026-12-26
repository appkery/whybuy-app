package whybuy.toss

import io.ktor.client.HttpClient
import io.ktor.client.request.forms.FormDataContent
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.setBody
import io.ktor.client.request.url
import io.ktor.http.HttpMethod
import io.ktor.http.parameters
import kotlinx.serialization.json.JsonObject
import whybuy.Credentials
import whybuy.broker.BrokerClient
import whybuy.broker.BrokerException
import whybuy.broker.KeyGates
import whybuy.broker.Reply
import whybuy.text

/** 토스증권에서 호출할 수 있는 API 전체 목록. 조회 API만 있으며 주문 API는 넣지 않는다. */
enum class TossReadApi(val path: String, val gapMillis: Long) {
    ACCOUNTS("/api/v1/accounts", 1_050),
    HOLDINGS("/api/v1/holdings", 250),
    BUYING_POWER("/api/v1/buying-power", 350),
    EXCHANGE_RATE("/api/v1/exchange-rate", 350),
    /** 주문을 넣는 API와 주소가 같지만 GET만 보낸다. */
    ORDER_LIST("/api/v1/orders", 250),
    STOCKS("/api/v1/stocks", 250),
}

class TossClient(http: HttpClient, credentials: Credentials, gates: KeyGates) : BrokerClient(http, credentials, gates) {

    /** [account]는 계좌번호가 아니라 계좌 목록이 알려주는 순번이다. */
    suspend fun get(api: TossReadApi, query: Map<String, String> = emptyMap(), account: String? = null): JsonObject =
        call(api.path, api.gapMillis, ::failureOf) { token ->
            method = HttpMethod.Get
            url(BASE_URL + api.path)
            query.forEach { (name, value) -> parameter(name, value) }
            header("authorization", "Bearer $token")
            account?.let { header("X-Tossinvest-Account", it) }
        }.json

    override suspend fun issueToken(): String {
        val reply = send {
            method = HttpMethod.Post
            url("$BASE_URL/oauth2/token")
            setBody(FormDataContent(parameters {
                append("grant_type", "client_credentials")
                append("client_id", credentials.appKey)
                append("client_secret", credentials.secretKey)
            }))
        }
        failureOf(reply)?.let { throw it }
        return requireToken(reply.json.text("access_token"))
    }

    private fun failureOf(reply: Reply): BrokerException? {
        if (reply.status < 400) return null
        // 토큰 발급 오류는 OAuth 형식, 나머지는 error 객체로 온다.
        val error = reply.json["error"] as? JsonObject
        val code = error?.text("code") ?: reply.json.text("error")
        val message = error?.text("message") ?: reply.json.text("error_description")
        return failure(
            code, message, reply.status,
            when (code) {
                "invalid_client" -> "Client ID와 Client Secret을 확인하세요."
                "access_denied", "ip-not-allowed" -> "토스증권 Open API 설정에 이 컴퓨터의 공인 IP를 등록하세요."
                else -> null
            },
        )
    }

    override fun isExpired(reply: Reply, error: BrokerException) = reply.status == 401
    override fun isLimited(reply: Reply, error: BrokerException) = reply.status == 429

    private companion object {
        const val BASE_URL = "https://openapi.tossinvest.com"
    }
}
