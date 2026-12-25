package xin.ctkqiang.internyet.protocol

enum class PacketType(val wireCode: Byte) {
    TX_START(0x01),
    TX_END(0x02),
    AUDIO_FRAME(0x03),
    HEARTBEAT(0x04);

    companion object {
        fun fromWireCode(code: Byte): PacketType? = entries.firstOrNull { it.wireCode == code }
    }
}
