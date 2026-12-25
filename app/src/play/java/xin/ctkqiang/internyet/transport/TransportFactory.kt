package xin.ctkqiang.internyet.transport

import android.content.Context

object TransportFactory {
    val isNearbySupported: Boolean = true

    fun create(context: Context, mode: TransportMode): LocalTransport = when (mode) {
        TransportMode.HOTSPOT_UDP -> HotspotUdpTransport(context.applicationContext)
        TransportMode.NEARBY -> NearbyConnectionsTransport(context.applicationContext)
    }
}
