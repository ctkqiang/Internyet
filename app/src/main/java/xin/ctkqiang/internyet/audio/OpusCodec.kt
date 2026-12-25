package xin.ctkqiang.internyet.audio

import io.github.jaredmdobson.concentus.OpusApplication
import io.github.jaredmdobson.concentus.OpusDecoder
import io.github.jaredmdobson.concentus.OpusEncoder
import io.github.jaredmdobson.concentus.OpusSignal

/**
 * RFC 6716 Opus encoder & decoder wrapper using pure-Java Concentus.
 * Configured for 16 kHz mono 20 ms voice frames at 20 kbps with in-band FEC and PLC.
 */
class OpusCodec {
    private var encoder: OpusEncoder = createEncoder()
    private var decoder: OpusDecoder = createDecoder()
    private val encodeScratch = ByteArray(AudioConfig.MAX_OPUS_FRAME_BYTES)

    private fun createEncoder(): OpusEncoder =
        OpusEncoder(
            AudioConfig.SAMPLE_RATE_HZ,
            AudioConfig.CHANNELS,
            OpusApplication.OPUS_APPLICATION_VOIP
        ).apply {
            setBitrate(AudioConfig.OPUS_BITRATE_BPS)
            setComplexity(AudioConfig.OPUS_COMPLEXITY)
            setSignalType(OpusSignal.OPUS_SIGNAL_VOICE)
            setUseInbandFEC(true)
            setPacketLossPercent(10)
        }

    private fun createDecoder(): OpusDecoder =
        OpusDecoder(AudioConfig.SAMPLE_RATE_HZ, AudioConfig.CHANNELS)

    @Synchronized
    fun encode(pcmFrame: ShortArray): ByteArray? {
        if (pcmFrame.size < AudioConfig.FRAME_SIZE_SAMPLES) return null
        return try {
            val encodedLen = encoder.encode(
                pcmFrame,
                0,
                AudioConfig.FRAME_SIZE_SAMPLES,
                encodeScratch,
                0,
                encodeScratch.size
            )
            if (encodedLen > 0) encodeScratch.copyOfRange(0, encodedLen) else null
        } catch (_: Exception) {
            null
        }
    }

    @Synchronized
    fun decode(opusPacket: ByteArray): ShortArray? {
        if (opusPacket.isEmpty()) return decodePlc()
        val output = ShortArray(AudioConfig.FRAME_SIZE_SAMPLES)
        return try {
            val decodedSamples = decoder.decode(
                opusPacket,
                0,
                opusPacket.size,
                output,
                0,
                AudioConfig.FRAME_SIZE_SAMPLES,
                false
            )
            if (decodedSamples > 0) {
                if (decodedSamples == output.size) output else output.copyOfRange(0, decodedSamples)
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Packet Loss Concealment (PLC) for smoothing a missing 20ms frame in the jitter buffer.
     */
    @Synchronized
    fun decodePlc(): ShortArray? {
        val output = ShortArray(AudioConfig.FRAME_SIZE_SAMPLES)
        return try {
            val decodedSamples = decoder.decode(
                null as ByteArray?,
                0,
                0,
                output,
                0,
                AudioConfig.FRAME_SIZE_SAMPLES,
                false
            )
            if (decodedSamples > 0) output else null
        } catch (_: Exception) {
            null
        }
    }

    @Synchronized
    fun resetEncoder() {
        encoder = createEncoder()
    }

    @Synchronized
    fun resetDecoder() {
        decoder = createDecoder()
    }

    @Synchronized
    fun wipe() {
        encodeScratch.fill(0)
        encoder = createEncoder()
        decoder = createDecoder()
    }
}
