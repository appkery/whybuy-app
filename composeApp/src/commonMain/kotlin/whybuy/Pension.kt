package whybuy

import kotlin.random.Random
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable

/** 사용자가 직접 적은 IRP 안의 상품 하나. 예금처럼 수량과 단가가 없는 상품이 있어 금액만 적는다. */
@Serializable
data class PensionProduct(
    /** 상품 이름을 고쳐도 적어 둔 이유가 이어지게 하는 값. */
    val id: String,
    val name: String,
    val invested: Long,
    val value: Long,
)

/** 은행이 조회 API를 주지 않아 사용자가 직접 적는 IRP. IRP는 금융회사마다 하나라 [institution]으로 구분한다. */
@Serializable
data class PensionAccount(
    val institution: String,
    /** 금액을 확인한 날. */
    val asOf: LocalDate,
    val products: List<PensionProduct>,
)

interface PensionStore {
    fun load(): List<PensionAccount>
    fun save(accounts: List<PensionAccount>)
}

/** 파일에 남기지 않는 저장소. */
class SessionPensionStore : PensionStore {
    private var accounts = emptyList<PensionAccount>()
    override fun load() = accounts
    override fun save(accounts: List<PensionAccount>) { this.accounts = accounts }
}

fun newPensionProductId() = Random.nextLong().toULong().toString(16)

/** "1,234,000원"처럼 적은 금액. 읽을 수 없거나 음수면 null이다. */
fun parseWon(text: String): Long? =
    text.trim().removeSuffix("원").filterNot { it == ',' || it == ' ' }.toLongOrNull()?.takeIf { it >= 0 }

fun parseDate(text: String): LocalDate? =
    runCatching { LocalDate.parse(text.trim().replace('.', '-')) }.getOrNull()

class PensionSource(private val account: PensionAccount) : AccountSource {
    override val markets = listOf(Market.PENSION)

    override suspend fun accountNumber() = account.institution
    override suspend fun domestic(): DomesticAccount = error("주식을 지원하지 않는 계좌입니다.")
    override suspend fun overseas(): OverseasAccount = error("주식을 지원하지 않는 계좌입니다.")
    override suspend fun trades(market: Market, from: LocalDate, to: LocalDate) = TradePage(emptyList(), truncated = false)

    override suspend fun pension(): PensionBalance {
        val holdings = account.products.map {
            val invested = it.invested.toDouble()
            val value = it.value.toDouble()
            Holding(
                market = Market.PENSION, symbol = it.id, name = it.name,
                quantity = 1.0, averagePrice = invested, currentPrice = value, value = value,
                profit = value - invested,
                profitRate = if (invested > 0) (value / invested - 1) * 100 else 0.0,
                valueKrw = value,
                asOf = account.asOf,
            )
        }.sortedByDescending { it.value }
        return PensionBalance(
            invested = holdings.sumOf { it.averagePrice },
            value = holdings.sumOf { it.value },
            profit = holdings.sumOf { it.profit },
            holdings = holdings,
        )
    }
}
