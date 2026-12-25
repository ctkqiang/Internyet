package xin.ctkqiang.internyet.crypto

import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class PacketAuthException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Authenticated packet encryption using AES-256-GCM with 96-bit unique nonces and 128-bit auth tags.
 * Every packet header is bound as Associated Authenticated Data (AAD), rejecting tampering and wrong PINs.
 */
class PacketCipher(
    private val secureRandom: SecureRandom = SecureRandom()
) {
    private val sessionNoncePrefix = ByteArray(4).also { secureRandom.nextBytes(it) }
    private val nonceCounter = AtomicLong(secureRandom.nextLong() and 0x0000_FFFF_FFFF_FFFFL)

    data class EncryptedPayload(
        val nonce: ByteArray,
        val ciphertextWithTag: ByteArray
    )

    fun encrypt(
        channelKey: ChannelKey,
        plaintext: ByteArray,
        associatedData: ByteArray
    ): EncryptedPayload {
        if (channelKey.isWiped) {
            throw PacketAuthException("Cannot encrypt with a wiped ChannelKey")
        }
        val nonce = nextNonce()
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            val keySpec = SecretKeySpec(channelKey.rawKeyForCipher(), ALGORITHM)
            cipher.init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, nonce))
            if (associatedData.isNotEmpty()) {
                cipher.updateAAD(associatedData)
            }
            val ciphertext = cipher.doFinal(plaintext)
            EncryptedPayload(nonce = nonce, ciphertextWithTag = ciphertext)
        } catch (e: GeneralSecurityException) {
            throw PacketAuthException("AES-256-GCM encryption failed", e)
        }
    }

    fun decrypt(
        channelKey: ChannelKey,
        nonce: ByteArray,
        ciphertextWithTag: ByteArray,
        associatedData: ByteArray
    ): ByteArray {
        if (channelKey.isWiped) {
            throw PacketAuthException("Cannot decrypt with a wiped ChannelKey")
        }
        if (nonce.size != NONCE_LEN_BYTES) {
            throw PacketAuthException("Invalid GCM nonce length: ${nonce.size}")
        }
        if (ciphertextWithTag.size < TAG_LEN_BYTES) {
            throw PacketAuthException("Ciphertext shorter than GCM tag")
        }
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            val keySpec = SecretKeySpec(channelKey.rawKeyForCipher(), ALGORITHM)
            cipher.init(Cipher.DECRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, nonce))
            if (associatedData.isNotEmpty()) {
                cipher.updateAAD(associatedData)
            }
            cipher.doFinal(ciphertextWithTag)
        } catch (e: AEADBadTagException) {
            throw PacketAuthException("AEAD authentication failed (wrong PIN, channel, or tampered packet)", e)
        } catch (e: GeneralSecurityException) {
            throw PacketAuthException("AES-256-GCM decryption failed", e)
        }
    }

    private fun nextNonce(): ByteArray {
        val counter = nonceCounter.incrementAndGet()
        val buf = ByteBuffer.allocate(NONCE_LEN_BYTES)
        buf.put(sessionNoncePrefix)
        buf.putLong(counter)
        return buf.array()
    }

    companion object {
        const val NONCE_LEN_BYTES = 12
        const val TAG_LEN_BYTES = 16
        private const val GCM_TAG_BITS = 128
        private const val ALGORITHM = "AES"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
