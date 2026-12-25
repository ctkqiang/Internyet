package xin.ctkqiang.internyet.audio

import kotlin.math.PI
import kotlin.math.sin

enum class CueTone {
    TX_GRANT,
    TX_END,
    FLOOR_BUSY,
    TX_TIMEOUT
}

/**
 * Generates clear walkie-talkie audio cue waveforms strictly in RAM (16 kHz mono 16-bit PCM).
 */
object ToneGenerator {
    fun synthesize(tone: CueTone): ShortArray = when (tone) {
        CueTone.TX_GRANT -> concat(
            sine(freqHz = 880.0, durationMs = 45, amplitude = 0.45),
            sine(freqHz = 1320.0, durationMs = 55, amplitude = 0.48),
            silence(durationMs = 120)
        )

        CueTone.TX_END -> concat(
            sine(freqHz = 740.0, durationMs = 60, amplitude = 0.42),
            silence(durationMs = 120)
        )

        CueTone.FLOOR_BUSY -> concat(
            sine(freqHz = 330.0, durationMs = 55, amplitude = 0.45),
            silence(durationMs = 30),
            sine(freqHz = 280.0, durationMs = 65, amplitude = 0.45),
            silence(durationMs = 120)
        )

        CueTone.TX_TIMEOUT -> concat(
            sine(freqHz = 520.0, durationMs = 70, amplitude = 0.48),
            silence(durationMs = 25),
            sine(freqHz = 415.0, durationMs = 95, amplitude = 0.48),
            silence(durationMs = 120)
        )
    }

    private fun sine(freqHz: Double, durationMs: Int, amplitude: Double): ShortArray {
        val sampleCount = (AudioConfig.SAMPLE_RATE_HZ * durationMs) / 1000
        val out = ShortArray(sampleCount)
        val fadeSamples = (sampleCount / 8).coerceAtLeast(1)
        for (i in 0 until sampleCount) {
            val env = when {
                i < fadeSamples -> i.toDouble() / fadeSamples
                i > sampleCount - fadeSamples -> (sampleCount - i).toDouble() / fadeSamples
                else -> 1.0
            }
            val angle = 2.0 * PI * freqHz * i / AudioConfig.SAMPLE_RATE_HZ
            out[i] = (sin(angle) * amplitude * env * Short.MAX_VALUE).toInt().toShort()
        }
        return out
    }

    private fun silence(durationMs: Int): ShortArray =
        ShortArray((AudioConfig.SAMPLE_RATE_HZ * durationMs) / 1000)

    private fun concat(vararg chunks: ShortArray): ShortArray {
        val total = chunks.sumOf { it.size }
        val result = ShortArray(total)
        var offset = 0
        for (chunk in chunks) {
            System.arraycopy(chunk, 0, result, offset, chunk.size)
            offset += chunk.size
        }
        return result
    }
}
