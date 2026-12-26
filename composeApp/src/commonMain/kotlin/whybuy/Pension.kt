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
    /** 사용자가 고른 시장. 고르지 않았으면 null이고 이름으로 짐작한다. */
    val market: Market? = null,
)

private val US_PRODUCT = Regex("미국|S&P|나스닥|NASDAQ|다우존스", RegexOption.IGNORE_CASE)

/** IRP 상품이나 국내 상장 종목을 어느 시장에 보여줄지 이름으로 짐작한다. 예금이나 TDF처럼 알 수 없으면 국내로 본다. */
fun guessMarket(name: String) = if (US_PRODUCT.containsMatchIn(name)) Market.US else Market.KR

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

/** 직접 적은 상품을 국내와 미국 주식으로 나눠 보여준다. */
class PensionSource(private val account: PensionAccount) : AccountSource {
    private val holdings = account.products.map {
        val invested = it.invested.toDouble()
        val value = it.value.toDouble()
        Holding(
            market = it.market ?: guessMarket(it.name), symbol = it.id, name = it.name,
            quantity = 1.0, averagePrice = invested, currentPrice = value, value = value,
            profit = value - invested,
            profitRate = if (invested > 0) (value / invested - 1) * 100 else 0.0,
            valueKrw = value,
            asOf = account.asOf,
        )
    }.sortedByDescending { it.value }

    override val markets = listOf(Market.KR, Market.US).filter { market -> holdings.any { it.market == market } }
        .ifEmpty { listOf(Market.KR) }

    override suspend fun accountNumber() = account.institution

    override suspend fun domestic(): DomesticAccount {
        val rows = holdings.filter { it.market == Market.KR }
        return DomesticAccount(
            deposit = null, depositD2 = null, orderable = null,
            invested = rows.sumOf { it.averagePrice },
            value = rows.sumOf { it.value },
            profit = rows.sumOf { it.profit },
            holdings = rows,
        )
    }

    override suspend fun overseas(): OverseasAccount {
        val rows = holdings.filter { it.market == Market.US }
        return OverseasAccount(
            cash = emptyList(),
            investedKrw = rows.sumOf { it.averagePrice },
            // 원화로만 적어 달러 금액은 알 수 없다.
            valueUsd = 0.0,
            valueKrw = rows.sumOf { it.valueKrw },
            profitKrw = rows.sumOf { it.profit },
            holdings = rows,
        )
    }

    override suspend fun trades(market: Market, from: LocalDate, to: LocalDate) = TradePage(emptyList(), truncated = false)
}
