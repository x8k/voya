package it.x8k.brezza.core

import java.util.Base64

internal data class DecodedCredentialPayload(
    val iv: ByteArray,
    val ciphertext: ByteArray,
)

internal object CredentialPayload {
    private const val VERSION = "v1"
    private const val IV_BYTES = 12
    private const val MIN_CIPHERTEXT_BYTES = 16

    fun encode(iv: ByteArray, ciphertext: ByteArray): String {
        require(iv.size == IV_BYTES)
        require(ciphertext.size >= MIN_CIPHERTEXT_BYTES)
        val encoder = Base64.getEncoder()
        return "$VERSION.${encoder.encodeToString(iv)}.${encoder.encodeToString(ciphertext)}"
    }

    fun decode(value: String): DecodedCredentialPayload {
        val parts = value.split('.')
        require(parts.size == 3 && parts[0] == VERSION)
        val decoder = Base64.getDecoder()
        val iv = decoder.decode(parts[1])
        val ciphertext = decoder.decode(parts[2])
        require(iv.size == IV_BYTES)
        require(ciphertext.size >= MIN_CIPHERTEXT_BYTES)
        return DecodedCredentialPayload(iv, ciphertext)
    }
}
