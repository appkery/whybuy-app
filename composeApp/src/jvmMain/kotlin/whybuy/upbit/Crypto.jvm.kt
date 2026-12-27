package whybuy.upbit

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

internal actual fun sha512(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-512").digest(data)

internal actual fun hmacSha256(key: ByteArray, data: ByteArray) = hmac("HmacSHA256", key, data)

internal actual fun hmacSha512(key: ByteArray, data: ByteArray) = hmac("HmacSHA512", key, data)

private fun hmac(algorithm: String, key: ByteArray, data: ByteArray): ByteArray =
    Mac.getInstance(algorithm).apply { init(SecretKeySpec(key, algorithm)) }.doFinal(data)
