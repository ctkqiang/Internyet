package xin.ctkqiang.internyet.transport

import android.content.Context
import android.net.wifi.WifiManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import xin.ctkqiang.internyet.protocol.PacketCodec
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap

/**
 * Zero-Google-SDK local UDP transport for Wi-Fi LANs and Android mobile hotspots (no internet needed).
 *
 * Uses:
 * - Channel-scoped multicast group `239.73.78.<channelId>` (port `47800 + channelId`)
 * - Local subnet directed broadcast + `255.255.255.255` (hotspot AP resilience)
 * - Direct local unicast to discovered peer IPv4 addresses (lowest latency & highest reliability)
 *
 * Every socket bind and outbound datagram passes through [LocalNetworkGuard].
 */
class HotspotUdpTransport(
    private val context: Context
) : LocalTransport {

    override val mode: TransportMode = TransportMode.HOTSPOT_UDP

    private val _state = MutableStateFlow<TransportState>(TransportState.Stopped)
    override val state: StateFlow<TransportState> = _state.asStateFlow()

    private val _incomingPackets = MutableSharedFlow<ByteArray>(extraBufferCapacity = 128)
    override val incomingPackets: SharedFlow<ByteArray> = _incomingPackets.asSharedFlow()

    private val _transportPeerCount = MutableStateFlow(0)
    override val transportPeerCount: StateFlow<Int> = _transportPeerCount.asStateFlow()

    private val peerAddresses = ConcurrentHashMap<Long, PeerEndpoint>()
    private var scope: CoroutineScope? = null
    private var receiveJob: Job? = null
    private var reaperJob: Job? = null
    private var socket: MulticastSocket? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    @Volatile
    private var activeChannelId: Int = 1

    @Volatile
    private var activePort: Int = BASE_PORT + 1

    @Volatile
    private var activeMulticastGroup: InetAddress? = null

    @Volatile
    private var localSenderId: Long = 0L

    private data class PeerEndpoint(
        val address: Inet4Address,
        val lastSeenMs: Long
    )

    override suspend fun start(channelId: Int, localSenderId: Long, callsign: String) {
        stop()
        _state.value = TransportState.Starting

        this.activeChannelId = channelId
        this.activePort = BASE_PORT + channelId
        this.localSenderId = localSenderId

        withContext(Dispatchers.IO) {
            try {
                val multicastGroup = InetAddress.getByName("239.73.78.$channelId")
                LocalNetworkGuard.requireLocalAddress(multicastGroup)
                activeMulticastGroup = multicastGroup

                val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                multicastLock = wifiManager?.createMulticastLock("InterNyetMulticast")?.apply {
                    setReferenceCounted(false)
                    acquire()
                }

                val mSocket = MulticastSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    soTimeout = 1000
                    timeToLive = 1 // Strict single-hop local subnet TTL
                    bind(InetSocketAddress(activePort))
                }

                val localInterfaces = LocalNetworkGuard.findActiveLocalInterfaces()
                val joinedAny = joinMulticastOnInterfaces(mSocket, multicastGroup, localInterfaces)
                if (!joinedAny) {
                    // Best-effort default interface join (covers tethering AP when interface appears slightly later)
                    try {
                        @Suppress("DEPRECATION")
                        mSocket.joinGroup(multicastGroup)
                    } catch (_: Exception) {
                        // Still functional via subnet broadcast & unicast once hotspot/LAN is up
                    }
                }

                socket = mSocket
                val transportScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                scope = transportScope

                receiveJob = transportScope.launch { receiveLoop(mSocket) }
                reaperJob = transportScope.launch { peerReaperLoop() }

                _state.value = if (localInterfaces.isEmpty()) {
                    TransportState.Error(
                        error = TransportError.NO_LOCAL_NETWORK,
                        detail = "No active local Wi-Fi or hotspot interface found"
                    )
                } else {
                    TransportState.Active
                }
            } catch (e: Exception) {
                releaseResources()
                _state.value = TransportState.Error(
                    error = TransportError.SOCKET_FAILURE,
                    detail = e.message ?: "Failed to bind local UDP socket"
                )
            }
        }
    }

    override suspend fun stop() {
        releaseResources()
        _state.value = TransportState.Stopped
    }

    override suspend fun sendControl(wirePacket: ByteArray): Boolean = sendDatagram(wirePacket)

    override suspend fun sendAudioFrame(wirePacket: ByteArray): Boolean = sendDatagram(wirePacket)

    override fun wipeMemory() {
        peerAddresses.clear()
        _transportPeerCount.value = 0
    }

    private suspend fun sendDatagram(wirePacket: ByteArray): Boolean = withContext(Dispatchers.IO) {
        val sock = socket ?: return@withContext false
        if (sock.isClosed) return@withContext false

        val localInterfaces = LocalNetworkGuard.findActiveLocalInterfaces()
        if (localInterfaces.isNotEmpty() && _state.value is TransportState.Error) {
            _state.value = TransportState.Active
        }

        val targets = LinkedHashSet<InetAddress>()

        // 1. Direct unicast to known local peers (most reliable across hotspot AP isolation quirks)
        for (peer in peerAddresses.values) {
            if (LocalNetworkGuard.isStrictlyLocalAddress(peer.address)) {
                targets.add(peer.address)
            }
        }

        // 2. Local subnet directed broadcast(s)
        for (iface in localInterfaces) {
            iface.broadcastAddress?.let { targets.add(it) }
        }

        // 3. Channel multicast group
        activeMulticastGroup?.let { targets.add(it) }

        // 4. Limited LAN broadcast fallback if no interface broadcast was discovered
        if (localInterfaces.isEmpty()) {
            targets.add(InetAddress.getByName("255.255.255.255"))
        }

        var sentAny = false
        for (target in targets) {
            try {
                LocalNetworkGuard.requireLocalAddress(target)
                val packet = DatagramPacket(wirePacket, wirePacket.size, target, activePort)
                if (target.isMulticastAddress && localInterfaces.isNotEmpty()) {
                    // Explicitly send multicast on each local Wi-Fi/hotspot interface so Android
                    // does not route multicast out of a cellular interface.
                    for (iface in localInterfaces) {
                        try {
                            sock.networkInterface = iface.networkInterface
                            sock.send(packet)
                            sentAny = true
                        } catch (_: Exception) {
                        }
                    }
                } else {
                    sock.send(packet)
                    sentAny = true
                }
            } catch (_: Exception) {
                // Continue sending to remaining local targets
            }
        }
        sentAny
    }

    private suspend fun receiveLoop(mSocket: MulticastSocket) {
        val buf = ByteArray(PacketCodec.MAX_PACKET_LEN_BYTES + 64)
        while (scope?.isActive == true && !mSocket.isClosed) {
            try {
                val dp = DatagramPacket(buf, buf.size)
                mSocket.receive(dp)

                val sourceAddr = dp.address as? Inet4Address ?: continue
                if (!LocalNetworkGuard.isStrictlyLocalAddress(sourceAddr)) continue

                val wireBytes = buf.copyOfRange(0, dp.length)
                val header = PacketCodec.peekHeader(wireBytes) ?: continue
                if (header.senderId == localSenderId) continue
                if (header.channelId != activeChannelId) continue

                peerAddresses[header.senderId] = PeerEndpoint(
                    address = sourceAddr,
                    lastSeenMs = System.currentTimeMillis()
                )
                _transportPeerCount.value = peerAddresses.size

                if (_state.value is TransportState.Error) {
                    _state.value = TransportState.Active
                }

                _incomingPackets.tryEmit(wireBytes)
            } catch (_: SocketTimeoutException) {
                // Periodic wake to check active interfaces & cancellation
                val ifaces = LocalNetworkGuard.findActiveLocalInterfaces()
                if (ifaces.isNotEmpty() && _state.value is TransportState.Error) {
                    activeMulticastGroup?.let { joinMulticastOnInterfaces(mSocket, it, ifaces) }
                    _state.value = TransportState.Active
                }
            } catch (_: SocketException) {
                break
            } catch (_: Exception) {
                // Drop malformed/transient errors cleanly
            }
        }
    }

    private suspend fun peerReaperLoop() {
        while (scope?.isActive == true) {
            delay(2_000L)
            val cutoff = System.currentTimeMillis() - PEER_TTL_MS
            val iter = peerAddresses.entries.iterator()
            var removed = false
            while (iter.hasNext()) {
                if (iter.next().value.lastSeenMs < cutoff) {
                    iter.remove()
                    removed = true
                }
            }
            if (removed) {
                _transportPeerCount.value = peerAddresses.size
            }
        }
    }

    private fun joinMulticastOnInterfaces(
        mSocket: MulticastSocket,
        group: InetAddress,
        interfaces: List<LocalNetworkGuard.LocalInterfaceInfo>
    ): Boolean {
        var joined = false
        val groupSockAddr = InetSocketAddress(group, activePort)
        for (info in interfaces) {
            try {
                mSocket.joinGroup(groupSockAddr, info.networkInterface)
                joined = true
            } catch (_: Exception) {
                // Some virtual interfaces do not support multicast join
            }
        }
        return joined
    }

    private fun releaseResources() {
        receiveJob?.cancel()
        reaperJob?.cancel()
        scope?.cancel()
        receiveJob = null
        reaperJob = null
        scope = null

        val sock = socket
        socket = null
        if (sock != null && !sock.isClosed) {
            try {
                activeMulticastGroup?.let { group ->
                    @Suppress("DEPRECATION")
                    sock.leaveGroup(group)
                }
            } catch (_: Exception) {
            }
            try {
                sock.close()
            } catch (_: Exception) {
            }
        }

        try {
            if (multicastLock?.isHeld == true) {
                multicastLock?.release()
            }
        } catch (_: Exception) {
        }
        multicastLock = null
        activeMulticastGroup = null
        wipeMemory()
    }

    companion object {
        const val BASE_PORT = 47800
        private const val PEER_TTL_MS = 12_000L
    }
}
