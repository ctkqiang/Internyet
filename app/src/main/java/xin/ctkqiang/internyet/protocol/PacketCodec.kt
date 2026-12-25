package xin.ctkqiang.internyet.protocol

import xin.ctkqiang.internyet.crypto.ChannelKey
import xin.ctkqiang.internyet.crypto.PacketAuthException
import xin.ctkqiang.internyet.crypto.PacketCipher
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets

/**
 * Lightweight binary wire framing + AES-256-GCM envelope.
 *
 * Wire layout:
 *   [0..1]   Magic: 0x49 0x4E ("IN")
 *   [2]      Protocol version: 0x01
 *   [3]      Channel ID: 1..16
 *   [4]      PacketType: 1=TX_START, 2=TX_END, 3=AUDIO_FRAME, 4=HEARTBEAT
 *   [5]      Flags: 0x00
 *   [6..13]  Sender Ephemeral ID (Int64 BE)
 *   [14..17] Monotonic Sequence ID (Int32 BE)
 *   [18..25] Timestamp ms (Int64 BE)
 *   [26..27] Ciphertext+Tag Length (UInt16 BE)
 *   [28..39] AES-256-GCM Nonce (12 bytes)
 *   [40..N]  AES-256-GCM Ciphertext + 16-byte Tag (AAD = bytes [0..27])
 */
object PacketCodec {
    private const val MAGIC_0: Byte = 0x49 // 'I'
    private const val MAGIC_1: Byte = 0x4E // 'N'
    const val PROTOCOL_VERSION: Byte = 0x01
    const val HEADER_LEN_BYTES = 28
    const val MIN_PACKET_LEN_BYTES = HEADER_LEN_BYTES + PacketCipher.NONCE_LEN_BYTES + PacketCipher.TAG_LEN_BYTES
    const val MAX_PACKET_LEN_BYTES = 1400
    private const val MAX_CALLSIGN_BYTES = 32

    fun encodeEncrypted(
        packet: RadioPacket,
        channelKey: ChannelKey,
        cipher: PacketCipher
    ): ByteArray {
        require(packet.channelId == channelKey.channelId) {
            "Packet channel ${packet.channelId} does not match ChannelKey channel ${channelKey.channelId}"
        }

        val plaintext = encodePayload(packet.type, packet.payload)
        val encryptedPayloadLen = plaintext.size + PacketCipher.TAG_LEN_BYTES
        require(HEADER_LEN_BYTES + PacketCipher.NONCE_LEN_BYTES + encryptedPayloadLen <= MAX_PACKET_LEN_BYTES) {
            "Encoded packet exceeds MTU budget ($MAX_PACKET_LEN_BYTES bytes)"
        }

        val header = ByteBuffer.allocate(HEADER_LEN_BYTES).apply {
            put(MAGIC_0)
            put(MAGIC_1)
            put(PROTOCOL_VERSION)
            put(packet.channelId.toByte())
            put(packet.type.wireCode)
            put(0x00) // reserved flags
            putLong(packet.senderId)
            putInt(packet.sequence)
            putLong(packet.timestampMs)
            putShort(encryptedPayloadLen.toShort())
        }.array()

        val encrypted = try {
            cipher.encrypt(
                channelKey = channelKey,
                plaintext = plaintext,
                associatedData = header
            )
        } finally {
            plaintext.fill(0)
        }

        val wire = ByteArray(HEADER_LEN_BYTES + PacketCipher.NONCE_LEN_BYTES + encrypted.ciphertextWithTag.size)
        System.arraycopy(header, 0, wire, 0, HEADER_LEN_BYTES)
        System.arraycopy(encrypted.nonce, 0, wire, HEADER_LEN_BYTES, PacketCipher.NONCE_LEN_BYTES)
        System.arraycopy(
            encrypted.ciphertextWithTag,
            0,
            wire,
            HEADER_LEN_BYTES + PacketCipher.NONCE_LEN_BYTES,
            encrypted.ciphertextWithTag.size
        )
        return wire
    }

    fun peekHeader(wireBytes: ByteArray): PacketHeader? {
        if (wireBytes.size < MIN_PACKET_LEN_BYTES || wireBytes.size > MAX_PACKET_LEN_BYTES) {
            return null
        }
        if (wireBytes[0] != MAGIC_0 || wireBytes[1] != MAGIC_1) {
            return null
        }
        val version = wireBytes[2]
        if (version != PROTOCOL_VERSION) {
            return null
        }
        val channelId = wireBytes[3].toInt() and 0xFF
        val type = PacketType.fromWireCode(wireBytes[4]) ?: return null
        val flags = wireBytes[5]

        val buf = ByteBuffer.wrap(wireBytes, 6, HEADER_LEN_BYTES - 6)
        val senderId = buf.long
        val sequence = buf.int
        val timestampMs = buf.long
        val encryptedPayloadLen = buf.short.toInt() and 0xFFFF

        val expectedTotal = HEADER_LEN_BYTES + PacketCipher.NONCE_LEN_BYTES + encryptedPayloadLen
        if (encryptedPayloadLen < PacketCipher.TAG_LEN_BYTES || wireBytes.size != expectedTotal) {
            return null
        }

        return PacketHeader(
            version = version,
            channelId = channelId,
            type = type,
            flags = flags,
            senderId = senderId,
            sequence = sequence,
            timestampMs = timestampMs,
            encryptedPayloadLength = encryptedPayloadLen
        )
    }

    fun decodeAndDecrypt(
        wireBytes: ByteArray,
        expectedChannelId: Int,
        channelKey: ChannelKey,
        cipher: PacketCipher
    ): RadioPacket {
        val header = peekHeader(wireBytes)
            ?: throw PacketAuthException("Malformed or unsupported InterNyet packet header")

        if (header.channelId != expectedChannelId || channelKey.channelId != expectedChannelId) {
            throw PacketAuthException("Channel mismatch: packet=${header.channelId}, expected=$expectedChannelId")
        }

        val aad = wireBytes.copyOfRange(0, HEADER_LEN_BYTES)
        val nonce = wireBytes.copyOfRange(HEADER_LEN_BYTES, HEADER_LEN_BYTES + PacketCipher.NONCE_LEN_BYTES)
        val ciphertext = wireBytes.copyOfRange(
            HEADER_LEN_BYTES + PacketCipher.NONCE_LEN_BYTES,
            wireBytes.size
        )

        val plaintext = cipher.decrypt(
            channelKey = channelKey,
            nonce = nonce,
            ciphertextWithTag = ciphertext,
            associatedData = aad
        )

        val payload = try {
            decodePayload(header.type, plaintext)
        } finally {
            plaintext.fill(0)
        }

        return RadioPacket(
            channelId = header.channelId,
            type = header.type,
            senderId = header.senderId,
            sequence = header.sequence,
            timestampMs = header.timestampMs,
            payload = payload
        )
    }

    private fun encodePayload(type: PacketType, payload: PacketPayload): ByteArray {
        return when (type) {
            PacketType.TX_START -> {
                val p = payload as? PacketPayload.TxStart
                    ?: throw IllegalArgumentException("TX_START requires TxStart payload")
                val callsignBytes = p.callsign.toByteArray(StandardCharsets.UTF_8).take(MAX_CALLSIGN_BYTES).toByteArray()
                ByteBuffer.allocate(8 + 1 + callsignBytes.size).apply {
                    putLong(p.txSessionId)
                    put(callsignBytes.size.toByte())
                    put(callsignBytes)
                }.array()
            }

            PacketType.TX_END -> {
                val p = payload as? PacketPayload.TxEnd
                    ?: throw IllegalArgumentException("TX_END requires TxEnd payload")
                ByteBuffer.allocate(8).putLong(p.txSessionId).array()
            }

            PacketType.AUDIO_FRAME -> {
                val p = payload as? PacketPayload.AudioFrame
                    ?: throw IllegalArgumentException("AUDIO_FRAME requires AudioFrame payload")
                ByteBuffer.allocate(8 + p.opusData.size).apply {
                    putLong(p.txSessionId)
                    put(p.opusData)
                }.array()
            }

            PacketType.HEARTBEAT -> {
                val p = payload as? PacketPayload.Heartbeat
                    ?: throw IllegalArgumentException("HEARTBEAT requires Heartbeat payload")
                val callsignBytes = p.callsign.toByteArray(StandardCharsets.UTF_8).take(MAX_CALLSIGN_BYTES).toByteArray()
                ByteBuffer.allocate(1 + callsignBytes.size).apply {
                    put(callsignBytes.size.toByte())
                    put(callsignBytes)
                }.array()
            }
        }
    }

    private fun decodePayload(type: PacketType, plaintext: ByteArray): PacketPayload {
        val buf = ByteBuffer.wrap(plaintext)
        return when (type) {
            PacketType.TX_START -> {
                if (plaintext.size < 9) throw PacketAuthException("Truncated TX_START payload")
                val txSessionId = buf.long
                val len = buf.get().toInt() and 0xFF
                if (len > MAX_CALLSIGN_BYTES || buf.remaining() < len) {
                    throw PacketAuthException("Invalid TX_START callsign length")
                }
                val bytes = ByteArray(len)
                buf.get(bytes)
                PacketPayload.TxStart(txSessionId, String(bytes, StandardCharsets.UTF_8))
            }

            PacketType.TX_END -> {
                if (plaintext.size != 8) throw PacketAuthException("Invalid TX_END payload length")
                PacketPayload.TxEnd(buf.long)
            }

            PacketType.AUDIO_FRAME -> {
                if (plaintext.size <= 8) throw PacketAuthException("Truncated AUDIO_FRAME payload")
                val txSessionId = buf.long
                val opus = ByteArray(buf.remaining())
                buf.get(opus)
                PacketPayload.AudioFrame(txSessionId, opus)
            }

            PacketType.HEARTBEAT -> {
                if (plaintext.isEmpty()) throw PacketAuthException("Truncated HEARTBEAT payload")
                val len = buf.get().toInt() and 0xFF
                if (len > MAX_CALLSIGN_BYTES || buf.remaining() < len) {
                    throw PacketAuthException("Invalid HEARTBEAT callsign length")
                }
                val bytes = ByteArray(len)
                buf.get(bytes)
                PacketPayload.Heartbeat(String(bytes, StandardCharsets.UTF_8))
            }
        }
    }
}
