package xin.ctkqiang.internyet.transport

import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

enum class TransportMode {
    HOTSPOT_UDP,
    NEARBY
}

enum class TransportError {
    NONE,
    NO_LOCAL_NETWORK,
    RADIOS_DISABLED,
    PERMISSIONS_MISSING,
    TRANSPORT_UNAVAILABLE,
    SOCKET_FAILURE
}

data class RadioStatus(
    val bluetoothEnabled: Boolean = true,
    val wifiEnabled: Boolean = true
)

sealed class TransportState {
    data object Stopped : TransportState()
    data object Starting : TransportState()
    data object Active : TransportState()
    data class Error(
        val error: TransportError,
        val radioStatus: RadioStatus = RadioStatus(),
        val detail: String = ""
    ) : TransportState()
}

/**
 * Pluggable offline local transport abstraction.
 * Implementations exchange opaque encrypted InterNyet wire frames without touching the internet.
 */
interface LocalTransport {
    val mode: TransportMode
    val state: StateFlow<TransportState>
    val incomingPackets: SharedFlow<ByteArray>
    val transportPeerCount: StateFlow<Int>

    suspend fun start(channelId: Int, localSenderId: Long, callsign: String)
    suspend fun stop()

    /** Sends tiny PTT control / heartbeat frames (`TX_START`, `TX_END`, `HEARTBEAT`). */
    suspend fun sendControl(wirePacket: ByteArray): Boolean

    /** Optional hook invoked when a TX burst starts (e.g., opens Nearby Payload.Stream pipes). */
    suspend fun openAudioStream() {}

    /** Sends a single encrypted Opus audio wire frame. */
    suspend fun sendAudioFrame(wirePacket: ByteArray): Boolean

    /** Optional hook invoked when a TX burst ends (e.g., closes Nearby Payload.Stream pipes). */
    suspend fun closeAudioStream() {}

    /** Zeroes/clears all in-RAM peer tables and buffers. */
    fun wipeMemory()
}
