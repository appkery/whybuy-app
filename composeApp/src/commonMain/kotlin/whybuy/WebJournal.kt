package whybuy

import io.ktor.http.encodeURLParameter

const val WEB_URL = "https://www.whybuy.today"

/**
 * 웹의 일지 쓰기에 [trade]와 [reason]을 채워 여는 주소. 계좌번호와 키는 넣지 않는다.
 * 브라우저는 # 뒤를 서버로 보내지 않으므로, 웹에서 저장을 누르기 전까지는 내용이 이 컴퓨터를 벗어나지 않는다.
 * 항목 이름은 whybuy-web의 `src/lib/draft.ts`와 맞춘다.
 */
fun journalLink(webUrl: String, trade: Trade, reason: String): String {
    val fields = listOf(
        "market" to trade.market.name,
        "symbol" to trade.symbol,
        "stockName" to trade.name,
        "tradedOn" to formatDate(trade.date).replace('.', '-'),
        // 1원보다 싼 코인은 웹이 받는 8자리까지 보낸다.
        "price" to plainNumber(formatNumber(trade.price, if (trade.price < 1) 8 else 4)),
        "quantity" to plainNumber(formatQuantity(trade.quantity)),
        // 모르는 수수료를 0으로 채우면 사실처럼 보인다.
        "fee" to trade.cost?.let { plainNumber(formatNumber(it, 4)) }.orEmpty(),
        "thesis" to reason.trim(),
    )
    return "$webUrl/import#" + fields.filter { it.second.isNotEmpty() }
        .joinToString("&") { (name, value) -> "$name=${value.encodeURLParameter()}" }
}

private fun plainNumber(formatted: String) = formatted.replace(",", "")
    .let { if ('.' in it) it.trimEnd('0').trimEnd('.') else it }
