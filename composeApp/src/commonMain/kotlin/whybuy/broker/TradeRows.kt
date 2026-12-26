package whybuy.broker

import whybuy.TradeSide

/** 증권사 원장의 적요("현금매수", "주식매도" 등)에서 매매 방향을 읽는다. 매매가 아니면 null이다. */
internal fun sideOf(vararg descriptions: String): TradeSide? = when {
    descriptions.any { "매수" in it } -> TradeSide.BUY
    descriptions.any { "매도" in it } -> TradeSide.SELL
    else -> null
}

internal fun isDate(text: String) = text.length == 8 && text.all { it in '0'..'9' } && text != "00000000" && text != "99999999"

internal fun percent(profit: Double, invested: Double) = if (invested > 0) profit / invested * 100 else 0.0
