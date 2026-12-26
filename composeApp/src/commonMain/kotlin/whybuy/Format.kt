package whybuy

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlinx.datetime.LocalDate

fun formatNumber(value: Double, decimals: Int = 0): String {
    val scale = 10.0.pow(decimals).toLong()
    val scaled = (abs(value) * scale).roundToLong()
    val whole = (scaled / scale).toString().reversed().chunked(3).joinToString(",").reversed()
    val fraction = if (decimals == 0) "" else "." + (scaled % scale).toString().padStart(decimals, '0')
    return (if (value < 0 && scaled != 0L) "-" else "") + whole + fraction
}

fun formatMoney(value: Double, currency: String): String = when (currency) {
    "KRW" -> formatNumber(value) + "원"
    "USD" -> (if (value < 0) "-$" else "$") + formatNumber(abs(value), 2)
    "BTC" -> trimmed(value, 8) + " BTC"
    else -> formatNumber(value, 2) + " " + currency
}

/** 한 개 가격. 1원보다 싼 코인이 있어 가격이 낮을수록 소수점 아래를 더 보여준다. */
fun formatPrice(value: Double, market: Market, currency: String = market.currency): String = when {
    market != Market.CRYPTO || currency == "BTC" -> formatMoney(value, currency)
    else -> trimmed(value, if (abs(value) >= 1_000) 0 else if (abs(value) >= 1) 3 else 8) +
        if (currency == "KRW") "원" else " $currency"
}

private fun trimmed(value: Double, decimals: Int) = formatNumber(value, decimals)
    .let { if ('.' in it) it.trimEnd('0').trimEnd('.') else it }

fun formatSignedMoney(value: Double, currency: String) =
    (if (value > 0) "+" else "") + formatMoney(value, currency)

fun formatRate(value: Double) = (if (value > 0) "+" else "") + formatNumber(value, 2) + "%"

/** 미국 주식과 코인은 소수점 단위로 보유할 수 있다. 수량이 아주 많은 코인은 계산이 넘치지 않게 자릿수를 줄인다. */
fun formatQuantity(value: Double): String =
    trimmed(value, if (abs(value) >= 1_000_000) 2 else 8)

fun formatDate(yyyymmdd: String) =
    if (yyyymmdd.length == 8) "${yyyymmdd.take(4)}.${yyyymmdd.substring(4, 6)}.${yyyymmdd.drop(6)}" else yyyymmdd

fun formatDate(date: LocalDate) = formatDate(date.toString().replace("-", ""))

/** 이름 아래에 적는 말. 직접 적은 상품에는 종목 코드 대신 확인한 날을 보여준다. */
val Holding.caption get() = asOf?.let { "${formatDate(it)} 기준" } ?: symbol

fun maskAccount(number: String) =
    if (number.length < 8) number else number.take(4) + "-••" + number.substring(6, 8)
