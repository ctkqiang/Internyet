package xin.ctkqiang.internyet.crypto

import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.Ed25519KeyPairGenerator
import org.bouncycastle.crypto.params.Ed25519KeyGenerationParameters
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Ephemeral in-RAM session identity backed by an Ed25519 keypair.
 * Regenerated on launch and zeroed in memory on wipe/exit.
 */
class SessionIdentity private constructor(
    private val privateKeyBytes: ByteArray,
    private val publicKeyBytes: ByteArray,
    val ephemeralId: Long,
    val callsign: String
) : AutoCloseable {

    private val wiped = AtomicBoolean(false)

    val isWiped: Boolean
        get() = wiped.get()

    fun publicKeyCopy(): ByteArray {
        check(!wiped.get()) { "SessionIdentity has been wiped" }
        return publicKeyBytes.copyOf()
    }

    fun sign(message: ByteArray): ByteArray {
        check(!wiped.get()) { "SessionIdentity has been wiped" }
        val signer = Ed25519Signer()
        signer.init(true, Ed25519PrivateKeyParameters(privateKeyBytes, 0))
        signer.update(message, 0, message.size)
        return signer.generateSignature()
    }

    fun wipe() {
        if (wiped.compareAndSet(false, true)) {
            privateKeyBytes.fill(0)
            publicKeyBytes.fill(0)
        }
    }

    override fun close() = wipe()

    companion object {
        private val secureRandom = SecureRandom()

        fun generate(callsign: String = CallsignGenerator.generate()): SessionIdentity {
            val generator = Ed25519KeyPairGenerator()
            generator.init(Ed25519KeyGenerationParameters(secureRandom))
            val keyPair = generator.generateKeyPair()
            val priv = (keyPair.private as Ed25519PrivateKeyParameters).encoded
            val pub = (keyPair.public as Ed25519PublicKeyParameters).encoded

            val digest = SHA256Digest()
            digest.update(pub, 0, pub.size)
            val hash = ByteArray(digest.digestSize)
            digest.doFinal(hash, 0)

            val id = ByteBuffer.wrap(hash, 0, 8).long
            hash.fill(0)

            return SessionIdentity(
                privateKeyBytes = priv,
                publicKeyBytes = pub,
                ephemeralId = id,
                callsign = callsign
            )
        }

        fun verify(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
            if (publicKey.size != Ed25519PublicKeyParameters.KEY_SIZE) return false
            return try {
                val verifier = Ed25519Signer()
                verifier.init(false, Ed25519PublicKeyParameters(publicKey, 0))
                verifier.update(message, 0, message.size)
                verifier.verifySignature(signature)
            } catch (_: Exception) {
                false
            }
        }
    }
}
