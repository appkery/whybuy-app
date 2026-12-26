package whybuy

/** 한 시장 목록에 보여줄 행과 안내. */
data class MarketRows<T>(val rows: List<T>, val missing: List<String> = emptyList(), val note: String? = null)

/**
 * 국내 계좌에서 조회한 행 가운데 [group]이 미국인 것을 미국 목록으로 옮긴다.
 * 미국 조회가 실패해도 옮긴 행은 사라지지 않게 보여주고, 실패한 이유를 함께 남긴다.
 */
fun <T> splitByGroup(
    domestic: Load<MarketRows<T>>?,
    overseas: Load<MarketRows<T>>?,
    group: (T) -> Market,
    merge: (List<T>) -> List<T> = { it },
): Pair<Load<MarketRows<T>>?, Load<MarketRows<T>>?> {
    val loaded = domestic.valueOrNull ?: return domestic to overseas
    val (moved, kept) = loaded.rows.partition { group(it) == Market.US }
    if (moved.isEmpty()) return domestic to overseas
    val combined = when (overseas) {
        null -> Load.Ready(MarketRows(moved))
        Load.Loading -> Load.Loading
        is Load.Failed -> Load.Ready(MarketRows(moved, listOf(overseas.message)))
        is Load.Ready -> Load.Ready(overseas.value.copy(rows = merge(overseas.value.rows + moved)))
    }
    return Load.Ready(loaded.copy(rows = kept)) to combined
}

fun <S, T> Load<S>.map(transform: (S) -> T): Load<T> = when (this) {
    Load.Loading -> Load.Loading
    is Load.Failed -> this
    is Load.Ready -> Load.Ready(transform(value))
}
