package xin.ctkqiang.internyet.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import xin.ctkqiang.internyet.protocol.PacketCodec
import xin.ctkqiang.internyet.protocol.PacketPayload
import xin.ctkqiang.internyet.protocol.PacketType
import xin.ctkqiang.internyet.protocol.RadioPacket
import xin.ctkqiang.internyet.protocol.ReplayWindow

class CryptoAndProtocolTest {

    @Test
    fun `encrypt and decrypt round-trip succeeds for all packet types`() {
        val cipher = PacketCipher()
        val channelKey = ChannelKeyDerivation.derive(channelId = 7, passphrase = "sputnik-42")
        val identity = SessionIdentity.generate()

        val packets = listOf(
            RadioPacket(
                channelId = 7,
                type = PacketType.HEARTBEAT,
                senderId = identity.ephemeralId,
                sequence = 1,
                timestampMs = 1700000000001L,
                payload = PacketPayload.Heartbeat(identity.callsign)
            ),
            RadioPacket(
                channelId = 7,
                type = PacketType.TX_START,
                senderId = identity.ephemeralId,
                sequence = 2,
                timestampMs = 1700000000020L,
                payload = PacketPayload.TxStart(txSessionId = 999111L, callsign = identity.callsign)
            ),
            RadioPacket(
                channelId = 7,
                type = PacketType.AUDIO_FRAME,
                senderId = identity.ephemeralId,
                sequence = 3,
                timestampMs = 1700000000040L,
                payload = PacketPayload.AudioFrame(
                    txSessionId = 999111L,
                    opusData = byteArrayOf(0x78, 0x01, 0x22, 0x33, 0x44, 0x55, 0x66, 0x77)
                )
            ),
            RadioPacket(
                channelId = 7,
                type = PacketType.TX_END,
                senderId = identity.ephemeralId,
                sequence = 4,
                timestampMs = 1700000000500L,
                payload = PacketPayload.TxEnd(txSessionId = 999111L)
            )
        )

        for (original in packets) {
            val wire = PacketCodec.encodeEncrypted(original, channelKey, cipher)
            val decoded = PacketCodec.decodeAndDecrypt(wire, expectedChannelId = 7, channelKey, cipher)
            assertEquals(original, decoded)
        }

        channelKey.wipe()
        identity.wipe()
    }

    @Test
    fun `wrong PIN is rejected with PacketAuthException`() {
        val cipher = PacketCipher()
        val senderKey = ChannelKeyDerivation.derive(channelId = 3, passphrase = "correct-pin")
        val wrongPinKey = ChannelKeyDerivation.derive(channelId = 3, passphrase = "wrong-pin")
        val openKey = ChannelKeyDerivation.derive(channelId = 3, passphrase = "")

        val packet = RadioPacket(
            channelId = 3,
            type = PacketType.AUDIO_FRAME,
            senderId = 0x12345678L,
            sequence = 42,
            timestampMs = 1700000001000L,
            payload = PacketPayload.AudioFrame(txSessionId = 55L, opusData = byteArrayOf(1, 2, 3, 4))
        )

        val wire = PacketCodec.encodeEncrypted(packet, senderKey, cipher)

        try {
            PacketCodec.decodeAndDecrypt(wire, expectedChannelId = 3, wrongPinKey, cipher)
            fail("Expected PacketAuthException for wrong PIN")
        } catch (_: PacketAuthException) {
            // expected
        }

        try {
            PacketCodec.decodeAndDecrypt(wire, expectedChannelId = 3, openKey, cipher)
            fail("Expected PacketAuthException when open channel decrypts PIN-protected packet")
        } catch (_: PacketAuthException) {
            // expected
        }

        senderKey.wipe()
        wrongPinKey.wipe()
        openKey.wipe()
    }

    @Test
    fun `tampered header AAD or ciphertext fails AEAD authentication`() {
        val cipher = PacketCipher()
        val key = ChannelKeyDerivation.derive(channelId = 1, passphrase = "ctcss")
        val packet = RadioPacket(
            channelId = 1,
            type = PacketType.TX_START,
            senderId = 1001L,
            sequence = 10,
            timestampMs = 1700000002000L,
            payload = PacketPayload.TxStart(txSessionId = 77L, callsign = "NODE-ABCD")
        )

        val wire = PacketCodec.encodeEncrypted(packet, key, cipher)

        // Flip a bit in the sequence header field (bound as AAD)
        val headerTampered = wire.copyOf()
        headerTampered[17] = (headerTampered[17].toInt() xor 0x01).toByte()
        try {
            PacketCodec.decodeAndDecrypt(headerTampered, expectedChannelId = 1, key, cipher)
            fail("Expected PacketAuthException for tampered AAD header")
        } catch (_: PacketAuthException) {
            // expected
        }

        // Flip a bit in ciphertext
        val bodyTampered = wire.copyOf()
        bodyTampered[bodyTampered.lastIndex] = (bodyTampered[bodyTampered.lastIndex].toInt() xor 0x80).toByte()
        try {
            PacketCodec.decodeAndDecrypt(bodyTampered, expectedChannelId = 1, key, cipher)
            fail("Expected PacketAuthException for tampered ciphertext")
        } catch (_: PacketAuthException) {
            // expected
        }

        key.wipe()
    }

    @Test
    fun `channel keys are isolated across channels and wiped cleanly`() {
        val ch1 = ChannelKeyDerivation.derive(1, "same-pin")
        val ch2 = ChannelKeyDerivation.derive(2, "same-pin")

        assertFalse(ch1.channelTagCopy().contentEquals(ch2.channelTagCopy()))

        val rawRef = ch1.rawKeyForCipher()
        assertTrue(rawRef.any { it != 0.toByte() })
        ch1.wipe()
        assertTrue(ch1.isWiped)
        assertArrayEquals(ByteArray(32), rawRef)

        val cipher = PacketCipher()
        val pkt = RadioPacket(1, PacketType.HEARTBEAT, 1L, 1, 1L, PacketPayload.Heartbeat("NODE-1111"))
        try {
            PacketCodec.encodeEncrypted(pkt, ch1, cipher)
            fail("Expected PacketAuthException when encrypting with wiped key")
        } catch (_: PacketAuthException) {
            // expected
        }
        ch2.wipe()
    }

    @Test
    fun `ephemeral identity signs, verifies, and generates valid callsign`() {
        val identity = SessionIdentity.generate()
        assertTrue(Regex("^NODE-[0-9A-F]{4}$").matches(identity.callsign))

        val msg = "internyet-zero-trace".toByteArray()
        val sig = identity.sign(msg)
        assertTrue(SessionIdentity.verify(identity.publicKeyCopy(), msg, sig))

        val other = SessionIdentity.generate()
        assertNotEquals(identity.ephemeralId, other.ephemeralId)
        assertFalse(SessionIdentity.verify(other.publicKeyCopy(), msg, sig))

        identity.wipe()
        assertTrue(identity.isWiped)
        other.wipe()
    }

    @Test
    fun `replay window rejects duplicates and allows bounded out-of-order frames`() {
        val window = ReplayWindow()
        val sender = 42L

        assertTrue(window.accept(sender, 1))
        assertFalse(window.accept(sender, 1)) // duplicate
        assertTrue(window.accept(sender, 3)) // jump ahead
        assertTrue(window.accept(sender, 2)) // out-of-order within window
        assertFalse(window.accept(sender, 2)) // duplicate of out-of-order
        assertTrue(window.accept(sender, 100))
        assertFalse(window.accept(sender, 30)) // too old (>64 behind 100)
    }
}
