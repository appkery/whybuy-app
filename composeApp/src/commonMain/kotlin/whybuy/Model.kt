package whybuy

import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable

enum class Market(val label: String, val currency: String) {
    KR("국내", "KRW"),
    US("미국", "USD"),
}

data class Holding(
    val market: Market,
    val symbol: String,
    val name: String,
    val quantity: Double,
    val averagePrice: Double,
    val currentPrice: Double,
    val value: Double,
    val profit: Double,
    val profitRate: Double,
    val valueKrw: Double,
    /** 신용구분·대출일이 다르면 같은 종목도 별도 행으로 내려온다. */
    val lot: String = "",
) {
    val stockKey get() = stockKey(market, symbol)
    val rowKey get() = "$stockKey:$lot"
}

data class DomesticAccount(
    val deposit: Double,
    val depositD2: Double,
    val orderable: Double,
    val invested: Double,
    val value: Double,
    val profit: Double,
    val holdings: List<Holding>,
)

data class ForeignCash(val currency: String, val amount: Double)

data class OverseasAccount(
    val cash: List<ForeignCash>,
    val investedKrw: Double,
    val valueUsd: Double,
    val valueKrw: Double,
    val profitKrw: Double,
    val holdings: List<Holding>,
)

enum class TradeSide(val label: String) { BUY("매수"), SELL("매도"), OTHER("기타") }

data class Trade(
    val market: Market,
    val date: String,
    val number: String,
    val symbol: String,
    val name: String,
    val side: TradeSide,
    val description: String,
    val quantity: Double,
    val price: Double,
    val amount: Double,
    val cost: Double,
) {
    val stockKey get() = stockKey(market, symbol)
    val key get() = "$market:$date:$number"
}

/** [truncated]가 true면 페이지 상한에 걸려 일부만 가져온 것이다. */
data class TradePage(val trades: List<Trade>, val truncated: Boolean)

@Serializable
data class Memo(
    val key: String,
    val stockKey: String,
    val title: String,
    val text: String,
)

fun stockKey(market: Market, symbol: String) = "stock:$market:$symbol"

@Serializable
enum class Server(val label: String, val baseUrl: String) {
    REAL("실전투자", "https://api.kiwoom.com"),
    MOCK("모의투자", "https://mockapi.kiwoom.com"),
}

@Serializable
data class Credentials(val server: Server, val appKey: String, val secretKey: String) {
    // 로그나 예외 메시지에 키가 섞여 나가지 않게 한다.
    override fun toString() = "Credentials(server=$server)"
}

/** 증권사 하나의 조회 기능. 주문 기능은 의도적으로 두지 않는다. */
interface AccountSource {
    suspend fun accountNumber(): String
    suspend fun domestic(): DomesticAccount
    suspend fun overseas(): OverseasAccount
    suspend fun trades(market: Market, from: LocalDate, to: LocalDate): TradePage
}

interface CredentialStore {
    /** false면 앱을 닫을 때 키가 사라진다. */
    val persistent: Boolean
    suspend fun load(): Credentials?
    suspend fun save(credentials: Credentials)
    suspend fun clear()
}

interface MemoStore {
    fun load(): List<Memo>
    fun save(memos: List<Memo>)
}
