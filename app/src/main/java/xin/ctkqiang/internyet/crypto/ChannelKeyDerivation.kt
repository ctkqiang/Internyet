package xin.ctkqiang.internyet.crypto

import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.params.HKDFParameters
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Symmetric channel key derived strictly in RAM via HKDF-SHA256 from (channelId + optional PIN/passphrase).
 * Acts like a cryptographic CTCSS tone: devices with mismatched channel or PIN fail AEAD verification.
 */
class ChannelKey internal constructor(
    val channelId: Int,
    val hasPassphrase: Boolean,
    private val keyMaterial: ByteArray,
    private val tagMaterial: ByteArray
) : AutoCloseable {

    private val wiped = AtomicBoolean(false)

    val isWiped: Boolean
        get() = wiped.get()

    internal fun rawKeyForCipher(): ByteArray {
        check(!wiped.get()) { "ChannelKey has been wiped" }
        return keyMaterial
    }

    fun channelTagCopy(): ByteArray {
        check(!wiped.get()) { "ChannelKey has been wiped" }
        return tagMaterial.copyOf()
    }

    fun wipe() {
        if (wiped.compareAndSet(false, true)) {
            keyMaterial.fill(0)
            tagMaterial.fill(0)
        }
    }

    override fun close() = wipe()
}

object ChannelKeyDerivation {
    const val MIN_CHANNEL = 1
    const val MAX_CHANNEL = 16
    private const val AEAD_KEY_LEN_BYTES = 32 // AES-256
    private const val CHANNEL_TAG_LEN_BYTES = 4

    fun derive(channelId: Int, passphrase: String = ""): ChannelKey {
        val chars = passphrase.trim().toCharArray()
        return try {
            derive(channelId, chars)
        } finally {
            chars.fill('\u0000')
        }
    }

    fun derive(channelId: Int, passphrase: CharArray): ChannelKey {
        require(channelId in MIN_CHANNEL..MAX_CHANNEL) {
            "Channel must be in $MIN_CHANNEL..$MAX_CHANNEL, got $channelId"
        }

        val hasPin = passphrase.isNotEmpty()
        val chStr = channelId.toString().padStart(2, '0')
        val prefix = "xin.ctkqiang.internyet:v1:ch:$chStr:".toByteArray(StandardCharsets.UTF_8)
        val pinBytes = if (hasPin) {
            val bb: ByteBuffer = StandardCharsets.UTF_8.encode(CharBuffer.wrap(passphrase))
            ByteArray(bb.remaining()).also { bb.get(it) }
        } else {
            "open-channel".toByteArray(StandardCharsets.UTF_8)
        }

        val ikm = ByteArray(prefix.size + pinBytes.size)
        System.arraycopy(prefix, 0, ikm, 0, prefix.size)
        System.arraycopy(pinBytes, 0, ikm, prefix.size, pinBytes.size)

        val salt = "InterNyet-HKDF-Salt-v1-CH$chStr".toByteArray(StandardCharsets.UTF_8)
        val info = "InterNyet-AES256GCM-ChannelKey-v1".toByteArray(StandardCharsets.UTF_8)

        val okm = ByteArray(AEAD_KEY_LEN_BYTES + CHANNEL_TAG_LEN_BYTES)
        try {
            val hkdf = HKDFBytesGenerator(SHA256Digest())
            hkdf.init(HKDFParameters(ikm, salt, info))
            hkdf.generateBytes(okm, 0, okm.size)

            val key = okm.copyOfRange(0, AEAD_KEY_LEN_BYTES)
            val tag = okm.copyOfRange(AEAD_KEY_LEN_BYTES, okm.size)
            return ChannelKey(
                channelId = channelId,
                hasPassphrase = hasPin,
                keyMaterial = key,
                tagMaterial = tag
            )
        } finally {
            ikm.fill(0)
            pinBytes.fill(0)
            okm.fill(0)
        }
    }
}
