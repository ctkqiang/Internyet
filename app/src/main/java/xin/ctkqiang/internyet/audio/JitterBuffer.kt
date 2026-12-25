package xin.ctkqiang.internyet.audio

import java.util.TreeMap

/**
 * Small RAM-only sequence-ordered jitter buffer for 20ms Opus frames.
 * Absorbs minor Wi-Fi / Bluetooth burst jitter while keeping walkie-talkie latency tight (~60ms).
 */
class JitterBuffer(
    private val targetDepthFrames: Int = 3, // 60ms playout delay
    private val maxDepthFrames: Int = 12    // 240ms cap
) {
    private val frames = TreeMap<Int, ByteArray>()
    private var nextExpectedSeq: Int? = null
    private var primed: Boolean = false

    @Synchronized
    fun push(sequence: Int, opusData: ByteArray) {
        val expected = nextExpectedSeq
        if (expected != null && sequence < expected) {
            // Arrived too late for playout
            return
        }
        frames[sequence] = opusData.copyOf()

        // Cap RAM & latency by dropping oldest frames if burst piles up
        while (frames.size > maxDepthFrames) {
            val oldestKey = frames.firstKey()
            frames.remove(oldestKey)?.fill(0)
            nextExpectedSeq = frames.firstKey()
        }

        if (!primed && frames.size >= targetDepthFrames) {
            primed = true
            if (nextExpectedSeq == null) {
                nextExpectedSeq = frames.firstKey()
            }
        }
    }

    /**
     * Returns the next Opus frame in sequence, or null if waiting to prime or a packet was lost.
     * [PopResult.Waiting] means buffer is still priming; [PopResult.Missing] means invoke PLC.
     */
    @Synchronized
    fun pop(): PopResult {
        if (!primed) {
            return PopResult.Waiting
        }
        val expected = nextExpectedSeq ?: run {
            if (frames.isEmpty()) return PopResult.Empty
            frames.firstKey().also { nextExpectedSeq = it }
        }

        val exact = frames.remove(expected)
        if (exact != null) {
            nextExpectedSeq = expected + 1
            return PopResult.Frame(exact)
        }

        if (frames.isEmpty()) {
            return PopResult.Empty
        }

        // Packet `expected` is missing; advance cursor and let Opus PLC conceal this 20ms slot
        nextExpectedSeq = expected + 1
        return PopResult.Missing
    }

    @Synchronized
    fun clear() {
        for (frame in frames.values) {
            frame.fill(0)
        }
        frames.clear()
        nextExpectedSeq = null
        primed = false
    }

    sealed class PopResult {
        data object Waiting : PopResult()
        data object Empty : PopResult()
        data object Missing : PopResult()
        data class Frame(val opusData: ByteArray) : PopResult()
    }
}
