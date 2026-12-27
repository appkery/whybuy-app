package whybuy

import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable

enum class Market(val label: String, val title: String, val currency: String, val unit: String) {
    KR("국내", "국내 주식", "KRW", "주"),
    US("미국", "미국 주식", "USD", "주"),
    CRYPTO("코인", "코인", "KRW", "개"),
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
    /** 직접 적은 금액이면 확인한 날. 조회한 금액이면 null이다. */
    val asOf: LocalDate? = null,
    /** 어느 시장 목록에 보여줄지. 국내에 상장된 미국 ETF는 원화로 거래하지만 미국 주식에 보여준다. */
    val group: Market = market,
) {
    /** 직접 적은 IRP 상품. 수량과 단가가 없고, 미국 시장이라도 금액이 원화다. */
    val manual get() = asOf != null
    val currency get() = if (manual) "KRW" else market.currency
    /** IRP 상품은 시장을 바꿔도, 퇴직연금을 따로 보여주던 버전에서 적은 이유도 이어지도록 시장과 무관한 키를 쓴다. */
    val stockKey get() = if (manual) "stock:PENSION:$symbol" else stockKey(market, symbol)
    val rowKey get() = "$stockKey:$lot"
    /** 입금받은 코인은 산 가격을 알 수 없다. */
    val unknownCost get() = market == Market.CRYPTO && averagePrice <= 0
}

/** 보유 종목을 정렬하는 열. */
enum class HoldingColumn(private val label: String) {
    NAME("종목"), QUANTITY("수량"), VALUE("평가금액"), RATE("수익률");

    /** 직접 적은 상품만 있으면([manual]) 수량 대신 매입금액을 보여준다. */
    fun label(manual: Boolean) = if (this == QUANTITY && manual) "매입금액" else label
}

data class HoldingSort(val column: HoldingColumn, val descending: Boolean) {
    fun apply(holdings: List<Holding>): List<Holding> {
        fun <T : Comparable<T>> List<Holding>.by(key: (Holding) -> T) =
            if (descending) sortedByDescending(key) else sortedBy(key)
        return when (column) {
            HoldingColumn.NAME -> holdings.by { it.name }
            // 직접 적은 상품은 수량이 없어 맨 아래에 두고 매입금액으로 견준다.
            HoldingColumn.QUANTITY -> holdings.partition { !it.manual }
                .let { (counted, manual) -> counted.by { it.quantity } + manual.by { it.averagePrice * it.quantity } }
            // 미국 주식에는 달러와 원화 금액이 섞일 수 있어 원화로 견준다.
            HoldingColumn.VALUE -> holdings.by { it.valueKrw }
            // 수익률을 모르는 종목은 어느 방향으로 정렬해도 맨 아래에 둔다.
            HoldingColumn.RATE -> holdings.partition { !it.unknownCost }.let { (known, unknown) -> known.by { it.profitRate } + unknown }
        }
    }
}

data class DomesticAccount(
    /** 예수금과 주문 가능 금액은 알려주지 않는 증권사가 있어 비어 있을 수 있다. */
    val deposit: Double?,
    val depositD2: Double?,
    val orderable: Double?,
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

data class CryptoAccount(
    /** 주문에 묶인 금액까지 더한 원화. */
    val cash: Double,
    val orderable: Double,
    val invested: Double,
    val value: Double,
    val profit: Double,
    val holdings: List<Holding>,
    /** 거래되는 시장이 없어 평가금액에서 뺀 코인. */
    val unpriced: List<String> = emptyList(),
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
    /** 코인은 BTC나 USDT로도 사고판다. */
    val currency: String = market.currency,
    /** 어느 시장 목록에 보여줄지. [Holding.group]과 같다. */
    val group: Market = market,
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
enum class Broker(
    val label: String,
    val keyLabel: String,
    val secretLabel: String,
    val hasMock: Boolean = true,
    /** 사용자가 적어야 하는 계좌번호의 자릿수. 키로 번호를 알 수 있으면 null이다. */
    val accountDigits: IntRange? = null,
) {
    KIWOOM("키움증권", "App Key", "Secret Key"),
    KIS("한국투자증권", "App Key", "App Secret", accountDigits = 10..10),
    LS("LS증권", "App Key", "App Secret Key"),
    DB("DB증권", "App Key", "App Secret", accountDigits = 8..14),
    NH("NH투자증권", "App Key", "App Secret", accountDigits = 11..11),
    TOSS("토스증권", "Client ID", "Client Secret", hasMock = false),
    MERITZ("메리츠증권", "App Key", "App Secret", hasMock = false, accountDigits = 8..14),
    KB("KB증권", "App Key", "App Secret", hasMock = false, accountDigits = 8..14),
    UPBIT("업비트", "Access Key", "Secret Key", hasMock = false),
    BITHUMB("빗썸", "Access Key", "Secret Key", hasMock = false),
    ;

    /** 코인 거래소. 계좌번호가 없어 하나씩만 연결한다. */
    val exchange get() = this == UPBIT || this == BITHUMB
}

/** 업비트는 계좌를 구분할 번호를 주지 않아 하나만 연결한다. 키를 새로 발급받아도 같은 계좌로 이어진다. */
const val UPBIT_ACCOUNT = "upbit"
/** 빗썸도 계좌번호를 주지 않는다. */
const val BITHUMB_ACCOUNT = "bithumb"

@Serializable
enum class Server(val label: String) { REAL("실전투자"), MOCK("모의투자") }

@Serializable
data class Credentials(
    val server: Server,
    val appKey: String,
    val secretKey: String,
    /** 키움만 지원하던 버전이 저장한 키에는 없다. */
    val broker: Broker = Broker.KIWOOM,
    /** 사용자가 적은 계좌번호. 키로 번호를 알 수 있는 증권사는 비워 둔다. */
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

/** 증권사나 거래소 하나의 조회 기능. 주문 기능은 의도적으로 두지 않는다. */
interface AccountSource {
    /** 이 계좌로 거래할 수 있는 시장. 여기 없는 시장은 조회하지도 보여주지도 않는다. */
    val markets: List<Market> get() = listOf(Market.KR, Market.US)
    suspend fun accountNumber(): String
    suspend fun domestic(): DomesticAccount
    suspend fun overseas(): OverseasAccount
    suspend fun crypto(): CryptoAccount = error("코인을 지원하지 않는 계좌입니다.")
    suspend fun trades(market: Market, from: LocalDate, to: LocalDate): TradePage
}

interface CredentialStore {
    /** 키를 저장하는 곳. 화면에 보여준다. null이면 앱을 닫을 때 키가 사라진다. */
    val location: String?
    suspend fun load(): List<SavedAccount>
    /** 저장된 목록을 통째로 바꾼다. 빈 목록이면 저장된 키를 모두 지운다. */
    suspend fun save(accounts: List<SavedAccount>)
}

interface MemoStore {
    fun load(): List<Memo>
    fun save(memos: List<Memo>)
}
