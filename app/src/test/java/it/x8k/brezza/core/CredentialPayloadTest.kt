package it.x8k.brezza.core

import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CredentialPayloadTest {
    @Test
    fun roundTripsVersionedEncryptedPayload() {
        val iv = ByteArray(12) { it.toByte() }
        val ciphertext = ByteArray(32) { (it * 2).toByte() }

        val decoded = CredentialPayload.decode(CredentialPayload.encode(iv, ciphertext))

        assertTrue(iv.contentEquals(decoded.iv))
        assertTrue(ciphertext.contentEquals(decoded.ciphertext))
    }

    @Test
    fun rejectsInvalidIvAndCiphertextSizes() {
        assertThrows(IllegalArgumentException::class.java) {
            CredentialPayload.encode(ByteArray(11), ByteArray(16))
        }
        assertThrows(IllegalArgumentException::class.java) {
            CredentialPayload.encode(ByteArray(12), ByteArray(15))
        }
    }

    @Test
    fun rejectsMalformedOrTamperedPayloads() {
        assertThrows(IllegalArgumentException::class.java) {
            CredentialPayload.decode("not-a-payload")
        }
        assertThrows(IllegalArgumentException::class.java) {
            CredentialPayload.decode("v2.AAAAAAAAAAAAAAAAAAAAAA==.AAAAAAAAAAAAAAAAAAAAAA==")
        }
        assertThrows(IllegalArgumentException::class.java) {
            CredentialPayload.decode("v1.invalid-base64.AAAAAAAAAAAAAAAAAAAAAA==")
        }
    }
}
