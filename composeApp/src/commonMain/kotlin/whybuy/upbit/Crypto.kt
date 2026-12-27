package whybuy.upbit

internal expect fun sha512(data: ByteArray): ByteArray

internal expect fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray

internal expect fun hmacSha512(key: ByteArray, data: ByteArray): ByteArray
