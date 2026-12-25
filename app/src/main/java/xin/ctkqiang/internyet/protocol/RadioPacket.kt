package xin.ctkqiang.internyet.protocol

/**
 * Unencrypted (but AEAD-authenticated via AAD) packet header for fast local routing & dedup.
 */
data class PacketHeader(
    val version: Byte,
    val channelId: Int,
    val type: PacketType,
    val flags: Byte,
    val senderId: Long,
    val sequence: Int,
    val timestampMs: Long,
    val encryptedPayloadLength: Int
)

sealed class PacketPayload {
    data class TxStart(
        val txSessionId: Long,
        val callsign: String
    ) : PacketPayload()

    data class TxEnd(
        val txSessionId: Long
    ) : PacketPayload()

    data class AudioFrame(
        val txSessionId: Long,
        val opusData: ByteArray
    ) : PacketPayload() {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is AudioFrame) return false
            return txSessionId == other.txSessionId && opusData.contentEquals(other.opusData)
        }

        override fun hashCode(): Int {
            return 31 * txSessionId.hashCode() + opusData.contentHashCode()
        }
    }

    data class Heartbeat(
        val callsign: String
    ) : PacketPayload()
}

data class RadioPacket(
    val channelId: Int,
    val type: PacketType,
    val senderId: Long,
    val sequence: Int,
    val timestampMs: Long,
    val payload: PacketPayload
)
