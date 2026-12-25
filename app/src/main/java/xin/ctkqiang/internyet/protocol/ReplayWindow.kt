package xin.ctkqiang.internyet.protocol

/**
 * In-RAM per-sender 64-sequence sliding replay/duplicate filter.
 * Rejects duplicate packets (e.g., dual multicast + unicast reception or replays)
 * while accepting slight UDP out-of-order delivery within 64 frames.
 */
class ReplayWindow {
    private data class PeerWindow(
        var maxSeq: Int,
        var bitmap: Long
    )

    private val peers = HashMap<Long, PeerWindow>()

    @Synchronized
    fun accept(senderId: Long, sequence: Int): Boolean {
        val window = peers[senderId]
        if (window == null) {
            peers[senderId] = PeerWindow(maxSeq = sequence, bitmap = 1L)
            return true
        }

        val diff = sequence - window.maxSeq
        return when {
            diff > 0 -> {
                window.bitmap = if (diff >= 64) 1L else (window.bitmap shl diff) or 1L
                window.maxSeq = sequence
                true
            }
            diff == 0 -> false
            else -> {
                val age = -diff
                if (age >= 64) {
                    false
                } else {
                    val mask = 1L shl age
                    if ((window.bitmap and mask) != 0L) {
                        false
                    } else {
                        window.bitmap = window.bitmap or mask
                        true
                    }
                }
            }
        }
    }

    @Synchronized
    fun clear() {
        peers.clear()
    }
}
