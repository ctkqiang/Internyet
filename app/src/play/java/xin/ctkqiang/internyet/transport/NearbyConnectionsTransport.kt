package xin.ctkqiang.internyet.transport

import android.content.Context
import android.os.ParcelFileDescriptor
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionsClient
import com.google.android.gms.nearby.connection.ConnectionsStatusCodes
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.util.concurrent.ConcurrentHashMap

/**
 * Proximity transport powered by Google Play Services Nearby Connections (`Strategy.P2P_CLUSTER`).
 * Isolated to the `play` build flavor so `foss` compiles cleanly with zero Play Services code.
 *
 * - Service ID is strictly channel-namespaced: `xin.ctkqiang.internyet.ch01` .. `ch16`.
 * - Explicitly verifies Bluetooth + Wi-Fi are enabled before starting (never toggles radios silently).
 * - Uses `Payload.Bytes` for tiny PTT control frames (`TX_START`, `TX_END`, `HEARTBEAT`) and
 *   length-prefixed `Payload.Stream` pipes for encrypted Opus audio frames (with `Payload.Bytes` fallback).
 */
class NearbyConnectionsTransport(
    private val context: Context
) : LocalTransport {

    override val mode: TransportMode = TransportMode.NEARBY

    private val _state = MutableStateFlow<TransportState>(TransportState.Stopped)
    override val state: StateFlow<TransportState> = _state.asStateFlow()

    private val _incomingPackets = MutableSharedFlow<ByteArray>(extraBufferCapacity = 128)
    override val incomingPackets: SharedFlow<ByteArray> = _incomingPackets.asSharedFlow()

    private val _transportPeerCount = MutableStateFlow(0)
    override val transportPeerCount: StateFlow<Int> = _transportPeerCount.asStateFlow()

    private val connectionsClient: ConnectionsClient = Nearby.getConnectionsClient(context)
    private val connectedEndpoints = ConcurrentHashMap<String, String>()
    private val pendingConnections = ConcurrentHashMap.newKeySet<String>()
    private val activeOutboundStreams = ConcurrentHashMap<String, OutboundPipe>()
    private val incomingStreamPayloads = ConcurrentHashMap<Long, Payload>()

    private var scope: CoroutineScope? = null

    @Volatile
    private var localEndpointName: String = ""

    @Volatile
    private var currentServiceId: String = ""

    @Volatile
    private var started: Boolean = false

    private data class OutboundPipe(
        val writeFd: ParcelFileDescriptor,
        val output: DataOutputStream
    )

    override suspend fun start(channelId: Int, localSenderId: Long, callsign: String) {
        stop()
        _state.value = TransportState.Starting

        val radioStatus = RadioStatusChecker.check(context)
        if (!radioStatus.bluetoothEnabled || !radioStatus.wifiEnabled) {
            _state.value = TransportState.Error(
                error = TransportError.RADIOS_DISABLED,
                radioStatus = radioStatus,
                detail = "Bluetooth and Wi-Fi must both be enabled for Nearby proximity mode"
            )
            return
        }

        val serviceId = serviceIdForChannel(channelId)
        currentServiceId = serviceId
        localEndpointName = "$callsign:${java.lang.Long.toHexString(localSenderId)}"
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        started = true

        val advOptions = AdvertisingOptions.Builder()
            .setStrategy(Strategy.P2P_CLUSTER)
            .build()
        val discOptions = DiscoveryOptions.Builder()
            .setStrategy(Strategy.P2P_CLUSTER)
            .build()

        var advReady = false
        var discReady = false

        fun checkReady() {
            if (started && advReady && discReady) {
                _state.value = TransportState.Active
            }
        }

        connectionsClient
            .startAdvertising(localEndpointName, serviceId, connectionLifecycleCallback, advOptions)
            .addOnSuccessListener {
                advReady = true
                checkReady()
            }
            .addOnFailureListener { err ->
                handleStartFailure(err)
            }

        connectionsClient
            .startDiscovery(serviceId, endpointDiscoveryCallback, discOptions)
            .addOnSuccessListener {
                discReady = true
                checkReady()
            }
            .addOnFailureListener { err ->
                handleStartFailure(err)
            }
    }

    override suspend fun stop() {
        started = false
        closeAudioStream()
        try {
            connectionsClient.stopAdvertising()
            connectionsClient.stopDiscovery()
            connectionsClient.stopAllEndpoints()
        } catch (_: Exception) {
        }
        scope?.cancel()
        scope = null
        wipeMemory()
        _state.value = TransportState.Stopped
    }

    override suspend fun sendControl(wirePacket: ByteArray): Boolean {
        val peers = connectedEndpoints.keys.toList()
        if (peers.isEmpty()) return false
        return try {
            connectionsClient.sendPayload(peers, Payload.fromBytes(wirePacket))
            true
        } catch (_: Exception) {
            false
        }
    }

    override suspend fun openAudioStream() = withContext(Dispatchers.IO) {
        closeAudioStream()
        val peers = connectedEndpoints.keys.toList()
        for (endpointId in peers) {
            try {
                val pipe = ParcelFileDescriptor.createPipe()
                val readFd = pipe[0]
                val writeFd = pipe[1]
                val streamPayload = Payload.fromStream(readFd)
                connectionsClient.sendPayload(endpointId, streamPayload)
                val out = DataOutputStream(
                    BufferedOutputStream(ParcelFileDescriptor.AutoCloseOutputStream(writeFd), 1024)
                )
                activeOutboundStreams[endpointId] = OutboundPipe(writeFd = writeFd, output = out)
            } catch (_: Exception) {
                // Fallback to Payload.Bytes in sendAudioFrame if pipe creation fails
            }
        }
    }

    override suspend fun sendAudioFrame(wirePacket: ByteArray): Boolean = withContext(Dispatchers.IO) {
        val peers = connectedEndpoints.keys.toList()
        if (peers.isEmpty()) return@withContext false

        var sentAny = false
        val fallbackPeers = mutableListOf<String>()

        for (endpointId in peers) {
            val pipe = activeOutboundStreams[endpointId]
            if (pipe != null) {
                try {
                    synchronized(pipe) {
                        pipe.output.writeShort(wirePacket.size)
                        pipe.output.write(wirePacket)
                        pipe.output.flush()
                    }
                    sentAny = true
                } catch (_: Exception) {
                    closeSingleOutboundPipe(endpointId)
                    fallbackPeers.add(endpointId)
                }
            } else {
                fallbackPeers.add(endpointId)
            }
        }

        if (fallbackPeers.isNotEmpty()) {
            try {
                connectionsClient.sendPayload(fallbackPeers, Payload.fromBytes(wirePacket))
                sentAny = true
            } catch (_: Exception) {
            }
        }
        sentAny
    }

    override suspend fun closeAudioStream() = withContext(Dispatchers.IO) {
        val keys = activeOutboundStreams.keys.toList()
        for (endpointId in keys) {
            closeSingleOutboundPipe(endpointId)
        }
    }

    override fun wipeMemory() {
        connectedEndpoints.clear()
        pendingConnections.clear()
        incomingStreamPayloads.values.forEach { payload ->
            try {
                payload.close()
            } catch (_: Exception) {
            }
        }
        incomingStreamPayloads.clear()
        _transportPeerCount.value = 0
    }

    private fun closeSingleOutboundPipe(endpointId: String) {
        val pipe = activeOutboundStreams.remove(endpointId) ?: return
        try {
            synchronized(pipe) {
                pipe.output.flush()
                pipe.output.close()
            }
        } catch (_: Exception) {
        }
        try {
            pipe.writeFd.close()
        } catch (_: Exception) {
        }
    }

    private fun handleStartFailure(err: Exception) {
        val radioStatus = RadioStatusChecker.check(context)
        val errorCode = when {
            !radioStatus.bluetoothEnabled || !radioStatus.wifiEnabled -> TransportError.RADIOS_DISABLED
            err is SecurityException -> TransportError.PERMISSIONS_MISSING
            else -> TransportError.SOCKET_FAILURE
        }
        _state.value = TransportState.Error(
            error = errorCode,
            radioStatus = radioStatus,
            detail = err.message ?: "Nearby Connections failed to start"
        )
    }

    private val endpointDiscoveryCallback = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
            if (!started || info.serviceId != currentServiceId) return
            if (connectedEndpoints.containsKey(endpointId) || !pendingConnections.add(endpointId)) return

            // Deterministic glare avoidance: lexicographically smaller name initiates immediately;
            // the other side waits briefly and initiates only if still unconnected.
            val initiateNow = localEndpointName <= info.endpointName
            scope?.launch {
                if (!initiateNow) {
                    delay(1_200L)
                    if (!started || connectedEndpoints.containsKey(endpointId)) {
                        pendingConnections.remove(endpointId)
                        return@launch
                    }
                }
                connectionsClient
                    .requestConnection(localEndpointName, endpointId, connectionLifecycleCallback)
                    .addOnFailureListener {
                        pendingConnections.remove(endpointId)
                    }
            }
        }

        override fun onEndpointLost(endpointId: String) {
            pendingConnections.remove(endpointId)
        }
    }

    private val connectionLifecycleCallback = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
            // Auto-accept within the channel-namespaced Service ID;
            // every payload is end-to-end authenticated with AES-256-GCM + channel PIN.
            connectionsClient.acceptConnection(endpointId, payloadCallback)
        }

        override fun onConnectionResult(endpointId: String, result: ConnectionResolution) {
            pendingConnections.remove(endpointId)
            if (result.status.statusCode == ConnectionsStatusCodes.STATUS_OK) {
                connectedEndpoints[endpointId] = endpointId
                _transportPeerCount.value = connectedEndpoints.size
            }
        }

        override fun onDisconnected(endpointId: String) {
            pendingConnections.remove(endpointId)
            connectedEndpoints.remove(endpointId)
            closeSingleOutboundPipe(endpointId)
            _transportPeerCount.value = connectedEndpoints.size
        }
    }

    private val payloadCallback = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            when (payload.type) {
                Payload.Type.BYTES -> {
                    val bytes = payload.asBytes() ?: return
                    _incomingPackets.tryEmit(bytes)
                }

                Payload.Type.STREAM -> {
                    val stream = payload.asStream()?.asInputStream() ?: return
                    incomingStreamPayloads[payload.id] = payload
                    scope?.launch {
                        readFramedStream(payload.id, DataInputStream(BufferedInputStream(stream, 2048)))
                    }
                }

                else -> Unit
            }
        }

        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {
            if (update.status != PayloadTransferUpdate.Status.IN_PROGRESS) {
                incomingStreamPayloads.remove(update.payloadId)
            }
        }
    }

    private suspend fun readFramedStream(payloadId: Long, input: DataInputStream) {
        try {
            while (scope?.isActive == true) {
                val frameLen = input.readUnsignedShort()
                if (frameLen < PacketCodec.MIN_PACKET_LEN_BYTES || frameLen > PacketCodec.MAX_PACKET_LEN_BYTES) {
                    break
                }
                val frame = ByteArray(frameLen)
                input.readFully(frame)
                _incomingPackets.tryEmit(frame)
            }
        } catch (_: EOFException) {
            // Normal TX_END pipe close
        } catch (_: Exception) {
            // Stream closed/interrupted
        } finally {
            incomingStreamPayloads.remove(payloadId)
            try {
                input.close()
            } catch (_: Exception) {
            }
        }
    }

    companion object {
        fun serviceIdForChannel(channelId: Int): String =
            "xin.ctkqiang.internyet.ch${channelId.toString().padStart(2, '0')}"
    }
}
