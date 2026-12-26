package whybuy.broker

import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.request
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.Headers
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import whybuy.Broker
import whybuy.Credentials
import whybuy.Server
import whybuy.Trade

/** 증권사가 돌려준 오류. 메시지에 키나 계좌번호를 넣지 않는다. */
class BrokerException(val code: String?, message: String) : Exception(message)

/**
 * 키 하나가 함께 쓰는 접근토큰과 호출 순서.
 * 토스증권은 토큰을 새로 받으면 앞의 토큰이 끊기고, NH투자증권은 발급할 때마다 알림을 보내므로
 * 같은 키를 쓰는 계좌는 토큰 하나를 나눠 쓴다. 토큰은 메모리에만 둔다.
 */
class KeyGate {
    internal val mutex = Mutex()
    internal var token: String? = null
    private val lastCalls = mutableMapOf<String, TimeSource.Monotonic.ValueTimeMark>()

    /** 같은 [group]을 [gapMillis]보다 자주 부르지 않게 기다린다. */
    internal suspend fun pace(group: String, gapMillis: Long) {
        lastCalls[group]?.let { last ->
            val wait = gapMillis.milliseconds - last.elapsedNow()
            if (wait.isPositive()) delay(wait)
        }
        lastCalls[group] = TimeSource.Monotonic.markNow()
    }
}

class KeyGates {
    private val gates = mutableMapOf<String, KeyGate>()
    fun of(credentials: Credentials) = with(credentials) { gates.getOrPut("$broker:$server:$appKey:$secretKey") { KeyGate() } }
}

class Reply(val status: Int, val headers: Headers, val json: JsonObject)

class Pages(val bodies: List<JsonObject>, val truncated: Boolean) {
    /** 같은 자리에 객체가 오기도 하고 배열이 오기도 한다. */
    fun rows(name: String): List<JsonObject> = bodies.flatMap { it.rows(name) }

    /** 일부만 읽은 잔고를 전체처럼 보여주지 않는다. */
    fun complete(): Pages =
        if (truncated) throw BrokerException(null, "보유 종목을 끝까지 불러오지 못했습니다.") else this
}

internal fun JsonObject.rows(name: String): List<JsonObject> = when (val block = this[name]) {
    is JsonArray -> block.filterIsInstance<JsonObject>()
    is JsonObject -> listOf(block)
    else -> emptyList()
}

/** 토큰 발급, 호출 간격, 만료된 토큰 갱신을 맡는다. 무엇이 오류인지는 증권사마다 다르다. */
abstract class BrokerClient(private val http: HttpClient, val credentials: Credentials, gates: KeyGates) {
    private val gate = gates.of(credentials)
    private val broker: Broker get() = credentials.broker

    protected abstract suspend fun issueToken(): String
    protected abstract fun isExpired(reply: Reply, error: BrokerException): Boolean
    protected abstract fun isLimited(reply: Reply, error: BrokerException): Boolean

    /** 키 하나로 한 번에 하나씩만 호출한다. */
    protected suspend fun call(
        group: String,
        gapMillis: Long,
        error: (Reply) -> BrokerException?,
        build: HttpRequestBuilder.(token: String) -> Unit,
    ): Reply = gate.mutex.withLock { attempt(group, gapMillis, error, build) }

    private suspend fun attempt(
        group: String,
        gapMillis: Long,
        error: (Reply) -> BrokerException?,
        build: HttpRequestBuilder.(token: String) -> Unit,
    ): Reply {
        var renewedToken = false
        var waits = 0
        while (true) {
            val token = gate.token ?: issueToken().also { gate.token = it }
            gate.pace(group, gapMillis)
            val reply = send { build(token) }
            val failure = error(reply) ?: return reply
            when {
                !renewedToken && isExpired(reply, failure) -> {
                    renewedToken = true
                    gate.token = null
                }
                waits < 2 && isLimited(reply, failure) -> delay(1_100L * ++waits)
                else -> throw failure
            }
        }
    }

    protected suspend fun send(build: HttpRequestBuilder.() -> Unit): Reply {
        val response: HttpResponse
        val text: String
        try {
            response = http.request(build)
            text = response.bodyAsText()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 원래 메시지에는 키나 계좌번호가 든 주소가 섞일 수 있어 쓰지 않는다.
            throw BrokerException(null, "${broker.label} 서버에 연결하지 못했습니다. 인터넷 연결을 확인한 뒤 다시 시도하세요.")
        }
        val status = response.status.value
        val json = runCatching { Json.parseToJsonElement(text) as JsonObject }.getOrElse {
            throw BrokerException(null, "${broker.label} 서버의 응답을 읽지 못했습니다. (HTTP $status)")
        }
        return Reply(status, response.headers, json)
    }

    protected fun failure(code: String, message: String, status: Int, hint: String? = null) = BrokerException(
        code.ifBlank { null },
        listOfNotNull(message.ifBlank { "${broker.label} 서버 오류 (HTTP $status)" }, hint).joinToString("\n"),
    )

    /** 실전투자로 고른 키가 모의투자용이면 가상 금액이 실제 자산에 더해지므로 막는다. */
    protected fun mockKeyFailure(message: String) =
        if (credentials.server == Server.REAL && "모의투자" in message) {
            BrokerException(null, "모의투자용 키입니다. 구분을 모의투자로 바꿔 연결하세요.")
        } else null

    protected fun requireToken(token: String) = token.ifBlank { throw BrokerException(null, "접근토큰을 받지 못했습니다.") }
}

/** 응답 블록이 없을 때, 조회는 끝났지만 자료가 없다는 뜻인지 오류인지 메시지로 가른다. */
internal fun saysDone(message: String) =
    listOf("완료", "정상적으로", "정상 처리", "조회가 계속").any { it in message } || saysEmpty(message)

internal fun saysEmpty(message: String) = Regex("(자료|내역|데이터|잔고)[가이]? ?.{0,6}(없|존재하지 않)").containsMatchIn(message)

/** "A005930"처럼 앞에 붙은 구분자를 뗀다. */
internal fun koreanSymbol(code: String) = if (code.length == 7 && code.startsWith("A")) code.drop(1) else code

internal fun LocalDate.compact() = toString().replace("-", "")

/** 증권사의 조회 기준일은 한국 시간이다. */
internal fun koreanToday(): LocalDate = Clock.System.now().toLocalDateTime(TimeZone.of("Asia/Seoul")).date

/** 거래번호가 없거나 겹치는 증권사의 거래에 순번을 붙인다. 메모가 붙는 값이라 순서가 바뀌지 않게 해야 한다. */
internal fun List<Trade>.withUniqueNumbers(): List<Trade> {
    val seen = mutableMapOf<String, Int>()
    return map { trade ->
        val count = (seen[trade.key] ?: 0) + 1
        seen[trade.key] = count
        if (count == 1) trade else trade.copy(number = "${trade.number}#$count")
    }
}
