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
    /** 여러 계좌를 합쳐 볼 때 이 종목을 가진 계좌. */
    val accounts: List<Session> = emptyList(),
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
    /** 여러 계좌를 합쳐 볼 때 불러오지 못해 빠진 계좌와 그 이유. */
    val missing: List<String> = emptyList(),
)

data class ForeignCash(val currency: String, val amount: Double)

data class OverseasAccount(
    val cash: List<ForeignCash>,
    val investedKrw: Double,
    val valueUsd: Double,
    val valueKrw: Double,
    val profitKrw: Double,
    val holdings: List<Holding>,
    val missing: List<String> = emptyList(),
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
    /** 수수료와 세금. 거래별로 알려주지 않는 증권사는 null이다. */
    val cost: Double?,
    /** 여러 계좌를 합쳐 볼 때 이 거래를 한 계좌. */
    val account: Session? = null,
) {
    val stockKey get() = stockKey(market, symbol)
    val key get() = "$market:$date:$number"
}

/** [truncated]가 true면 페이지 상한에 걸려 일부만 가져온 것이다. */
data class TradePage(
    val trades: List<Trade>,
    val truncated: Boolean,
    val missing: List<String> = emptyList(),
)

@Serializable
data class Memo(
    val key: String,
    val stockKey: String,
    val title: String,
    val text: String,
)

fun stockKey(market: Market, symbol: String) = "stock:$market:$symbol"

@Serializable
enum class Broker(val label: String, val secretLabel: String) {
    KIWOOM("키움증권", "Secret Key"),
    KIS("한국투자증권", "App Secret"),
}

@Serializable
enum class Server(val label: String) { REAL("실전투자"), MOCK("모의투자") }

@Serializable
data class Credentials(
    val server: Server,
    val appKey: String,
    val secretKey: String,
    /** 키움만 지원하던 버전이 저장한 키에는 없다. */
    val broker: Broker = Broker.KIWOOM,
    /** 사용자가 적은 계좌번호 10자리. 키로 번호를 알 수 있는 키움은 비워 둔다. */
    val account: String = "",
) {
    // 로그나 예외 메시지에 키가 섞여 나가지 않게 한다.
    override fun toString() = "Credentials(broker=$broker, server=$server)"
}

/** 저장해 두는 계좌 하나. 증권사는 계좌마다 키를 따로 발급한다. */
@Serializable
data class SavedAccount(
    val credentials: Credentials,
    /** 계좌를 하나만 저장하던 버전의 키에는 번호가 없어 비어 있다. */
    val number: String = "",
)

/** 저장된 내용이 깨져 다시 읽어도 소용없는 경우. 새 키로 덮어써도 된다. */
class CorruptCredentialsException(message: String) : Exception(message)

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
    suspend fun load(): List<SavedAccount>
    /** 저장된 목록을 통째로 바꾼다. 빈 목록이면 저장된 키를 모두 지운다. */
    suspend fun save(accounts: List<SavedAccount>)
}

interface MemoStore {
    fun load(): List<Memo>
    fun save(memos: List<Memo>)
}
