package whybuy

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToLong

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
    else -> formatNumber(value, 2) + " " + currency
}

fun formatSignedMoney(value: Double, currency: String) =
    (if (value > 0) "+" else "") + formatMoney(value, currency)

fun formatRate(value: Double) = (if (value > 0) "+" else "") + formatNumber(value, 2) + "%"

/** 미국 주식은 소수점 단위로 보유할 수 있다. */
fun formatQuantity(value: Double): String =
    if (value % 1.0 == 0.0) formatNumber(value) else formatNumber(value, 6).trimEnd('0')

fun formatDate(yyyymmdd: String) =
    if (yyyymmdd.length == 8) "${yyyymmdd.take(4)}.${yyyymmdd.substring(4, 6)}.${yyyymmdd.drop(6)}" else yyyymmdd

fun maskAccount(number: String) =
    if (number.length < 8) number else number.take(4) + "-••" + number.substring(6, 8)
