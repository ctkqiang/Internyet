package xin.ctkqiang.internyet.transport

import android.content.Context
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * FOSS build flavor TransportFactory: zero Google Play Services dependencies.
 */
object TransportFactory {
    val isNearbySupported: Boolean = false

    fun create(context: Context, mode: TransportMode): LocalTransport = when (mode) {
        TransportMode.HOTSPOT_UDP -> HotspotUdpTransport(context.applicationContext)
        TransportMode.NEARBY -> UnavailableNearbyTransport()
    }
}

private class UnavailableNearbyTransport : LocalTransport {
    override val mode: TransportMode = TransportMode.NEARBY
    private val _state = MutableStateFlow<TransportState>(
        TransportState.Error(
            error = TransportError.TRANSPORT_UNAVAILABLE,
            detail = "Nearby Connections is excluded in the FOSS build flavor"
        )
    )
    override val state: StateFlow<TransportState> = _state.asStateFlow()
    override val incomingPackets: SharedFlow<ByteArray> = MutableSharedFlow<ByteArray>().asSharedFlow()
    override val transportPeerCount: StateFlow<Int> = MutableStateFlow(0).asStateFlow()

    override suspend fun start(channelId: Int, localSenderId: Long, callsign: String) = Unit
    override suspend fun stop() = Unit
    override suspend fun sendControl(wirePacket: ByteArray): Boolean = false
    override suspend fun sendAudioFrame(wirePacket: ByteArray): Boolean = false
    override fun wipeMemory() = Unit
}
