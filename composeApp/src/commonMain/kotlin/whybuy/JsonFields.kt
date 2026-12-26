package whybuy

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal fun JsonObject.text(name: String): String =
    (this[name] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()

/** "-00000000196888", "56,900", "275.2400", "" 형식을 모두 읽는다. */
internal fun JsonObject.number(name: String): Double =
    text(name).replace(",", "").toDoubleOrNull() ?: 0.0
