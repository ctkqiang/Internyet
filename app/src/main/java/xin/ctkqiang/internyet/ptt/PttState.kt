package xin.ctkqiang.internyet.ptt

import xin.ctkqiang.internyet.transport.TransportMode
import xin.ctkqiang.internyet.transport.TransportState

/**
 * Single-speaker PTT floor-control states.
 */
sealed class PttState {
    data object Idle : PttState()

    data class RequestingTx(
        val txSessionId: Long,
        val requestedAtMs: Long
    ) : PttState()

    data class Transmitting(
        val txSessionId: Long,
        val startedAtMs: Long,
        val remainingSeconds: Int
    ) : PttState()

    data class Receiving(
        val speakerSenderId: Long,
        val speakerCallsign: String,
        val txSessionId: Long,
        val lastFrameAtMs: Long
    ) : PttState()
}

data class PeerInfo(
    val senderId: Long,
    val callsign: String,
    val lastSeenMs: Long
)

data class RadioUiSnapshot(
    val callsign: String = "NODE-0000",
    val channelId: Int = 1,
    val hasPin: Boolean = false,
    val transportMode: TransportMode = TransportMode.HOTSPOT_UDP,
    val transportState: TransportState = TransportState.Stopped,
    val pttState: PttState = PttState.Idle,
    val peers: List<PeerInfo> = emptyList(),
    val volume: Float = 0.85f,
    val squelch: Float = 0.15f,
    val micMuted: Boolean = false,
    val isNearbySupported: Boolean = true,
    val isWiped: Boolean = false
)
