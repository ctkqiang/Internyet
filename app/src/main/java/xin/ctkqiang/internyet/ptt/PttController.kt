package xin.ctkqiang.internyet.ptt

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import xin.ctkqiang.internyet.audio.AudioPipeline
import xin.ctkqiang.internyet.audio.CueTone
import xin.ctkqiang.internyet.crypto.ChannelKey
import xin.ctkqiang.internyet.crypto.ChannelKeyDerivation
import xin.ctkqiang.internyet.crypto.PacketAuthException
import xin.ctkqiang.internyet.crypto.PacketCipher
import xin.ctkqiang.internyet.crypto.SessionIdentity
import xin.ctkqiang.internyet.protocol.PacketCodec
import xin.ctkqiang.internyet.protocol.PacketPayload
import xin.ctkqiang.internyet.protocol.PacketType
import xin.ctkqiang.internyet.protocol.RadioPacket
import xin.ctkqiang.internyet.protocol.ReplayWindow
import xin.ctkqiang.internyet.transport.LocalTransport
import xin.ctkqiang.internyet.transport.TransportMode
import xin.ctkqiang.internyet.transport.TransportState
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Core PTT floor-control state machine, crypto lifecycle manager, and peer presence coordinator.
 *
 * Enforces:
 * - Single active channel at a time (CH 01..CH 16) with optional PIN key derivation
 * - Single-speaker floor control with deterministic collision resolution
 * - 30-second max continuous transmit safety timer
 * - Zero-trace RAM-only state wiped completely on channel switch or shutdown
 */
class PttController(
    private val transportProvider: (TransportMode) -> LocalTransport,
    private val audioPipeline: AudioPipeline,
    private val isNearbySupported: Boolean,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val stateMutex = Mutex()
    private val cipher = PacketCipher()
    private val replayWindow = ReplayWindow()
    private val sequenceCounter = AtomicInteger(0)
    private val secureRandom = SecureRandom()
    private val activePeers = ConcurrentHashMap<Long, PeerInfo>()

    private var identity: SessionIdentity = SessionIdentity.generate()
    private var channelKey: ChannelKey = ChannelKeyDerivation.derive(channelId = 1, passphrase = "")
    private var currentPinChars: CharArray = CharArray(0)
    private var activeTransport: LocalTransport? = null

    private var transportStateJob: Job? = null
    private var transportRxJob: Job? = null
    private var heartbeatJob: Job? = null
    private var txRequestJob: Job? = null
    private var txTimeoutJob: Job? = null
    private var rxWatchdogJob: Job? = null

    @Volatile
    private var pttHeldByUser: Boolean = false

    private val _uiState = MutableStateFlow(
        RadioUiSnapshot(
            callsign = identity.callsign,
            channelId = 1,
            hasPin = false,
            transportMode = TransportMode.HOTSPOT_UDP,
            transportState = TransportState.Stopped,
            pttState = PttState.Idle,
            isNearbySupported = isNearbySupported
        )
    )
    val uiState: StateFlow<RadioUiSnapshot> = _uiState.asStateFlow()

    fun start() {
        scope.launch {
            stateMutex.withLock {
                if (_uiState.value.isWiped) return@withLock
                if (activeTransport != null) return@withLock
                startTransportLocked(_uiState.value.transportMode, _uiState.value.channelId)
                startHeartbeatLoopLocked()
            }
        }
    }

    fun retryTransport() {
        scope.launch {
            stateMutex.withLock {
                if (_uiState.value.isWiped) return@withLock
                val snap = _uiState.value
                stopTransportLocked()
                startTransportLocked(snap.transportMode, snap.channelId)
            }
        }
    }

    fun switchChannel(newChannelId: Int, newPin: String? = null) {
        if (newChannelId !in ChannelKeyDerivation.MIN_CHANNEL..ChannelKeyDerivation.MAX_CHANNEL) return
        scope.launch {
            stateMutex.withLock {
                if (_uiState.value.isWiped) return@withLock
                abortActivePttLocked(sendTxEnd = true)

                if (newPin != null) {
                    currentPinChars.fill('\u0000')
                    currentPinChars = newPin.trim().toCharArray()
                }

                // Wipe previous channel key & RAM peer state immediately on channel switch
                channelKey.wipe()
                replayWindow.clear()
                activePeers.clear()

                channelKey = ChannelKeyDerivation.derive(newChannelId, currentPinChars)
                _uiState.update {
                    it.copy(
                        channelId = newChannelId,
                        hasPin = channelKey.hasPassphrase,
                        peers = emptyList(),
                        pttState = PttState.Idle
                    )
                }

                stopTransportLocked()
                startTransportLocked(_uiState.value.transportMode, newChannelId)
                sendHeartbeatLocked()
            }
        }
    }

    fun updatePin(newPin: String) {
        switchChannel(_uiState.value.channelId, newPin)
    }

    fun switchTransport(mode: TransportMode) {
        if (mode == TransportMode.NEARBY && !isNearbySupported) return
        scope.launch {
            stateMutex.withLock {
                if (_uiState.value.isWiped) return@withLock
                if (_uiState.value.transportMode == mode && activeTransport != null) return@withLock

                abortActivePttLocked(sendTxEnd = true)
                replayWindow.clear()
                activePeers.clear()
                stopTransportLocked()

                _uiState.update {
                    it.copy(
                        transportMode = mode,
                        peers = emptyList(),
                        pttState = PttState.Idle
                    )
                }

                startTransportLocked(mode, _uiState.value.channelId)
                sendHeartbeatLocked()
            }
        }
    }

    fun onPttPressed() {
        pttHeldByUser = true
        scope.launch {
            stateMutex.withLock {
                val snap = _uiState.value
                if (snap.isWiped) return@withLock

                if (snap.micMuted) {
                    audioPipeline.playCue(CueTone.FLOOR_BUSY)
                    return@withLock
                }

                when (snap.pttState) {
                    is PttState.Receiving -> {
                        // Remote peer holds the floor; reject politely
                        audioPipeline.playCue(CueTone.FLOOR_BUSY)
                        return@withLock
                    }

                    is PttState.RequestingTx, is PttState.Transmitting -> return@withLock

                    PttState.Idle -> {
                        val txSessionId = secureRandom.nextLong()
                        val now = clockMs()
                        _uiState.update {
                            it.copy(pttState = PttState.RequestingTx(txSessionId, now))
                        }

                        // Broadcast TX_START control packet to claim floor
                        sendPacketLocked(
                            type = PacketType.TX_START,
                            payload = PacketPayload.TxStart(
                                txSessionId = txSessionId,
                                callsign = identity.callsign
                            ),
                            isAudio = false
                        )

                        txRequestJob?.cancel()
                        txRequestJob = scope.launch {
                            delay(COLLISION_WINDOW_MS)
                            promoteToTransmitting(txSessionId)
                        }
                    }
                }
            }
        }
    }

    fun onPttReleased() {
        pttHeldByUser = false
        scope.launch {
            stateMutex.withLock {
                val current = _uiState.value.pttState
                if (current is PttState.RequestingTx || current is PttState.Transmitting) {
                    val wasTransmitting = current is PttState.Transmitting
                    abortActivePttLocked(sendTxEnd = true)
                    if (wasTransmitting) {
                        audioPipeline.playCue(CueTone.TX_END)
                    }
                }
            }
        }
    }

    fun setVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        audioPipeline.setVolume(clamped)
        _uiState.update { it.copy(volume = clamped) }
    }

    fun setSquelch(squelch: Float) {
        val clamped = squelch.coerceIn(0f, 1f)
        audioPipeline.setSquelch(clamped)
        _uiState.update { it.copy(squelch = clamped) }
    }

    fun setMicMuted(muted: Boolean) {
        audioPipeline.setMicMuted(muted)
        _uiState.update { it.copy(micMuted = muted) }
        if (muted) {
            onPttReleased()
        }
    }

    suspend fun wipeAndShutdown() {
        pttHeldByUser = false
        stateMutex.withLock {
            if (_uiState.value.isWiped) return@withLock
            abortActivePttLocked(sendTxEnd = true)
            heartbeatJob?.cancel()
            heartbeatJob = null
            stopTransportLocked()

            // Wipe all RAM secrets and buffers
            channelKey.wipe()
            identity.wipe()
            currentPinChars.fill('\u0000')
            currentPinChars = CharArray(0)
            replayWindow.clear()
            activePeers.clear()
            audioPipeline.wipeAndRelease()

            _uiState.update {
                it.copy(
                    callsign = "WIPED",
                    hasPin = false,
                    transportState = TransportState.Stopped,
                    pttState = PttState.Idle,
                    peers = emptyList(),
                    isWiped = true
                )
            }
        }
        scope.cancel()
    }

    private suspend fun promoteToTransmitting(expectedSessionId: Long) {
        stateMutex.withLock {
            if (!pttHeldByUser || _uiState.value.isWiped) {
                abortActivePttLocked(sendTxEnd = true)
                return@withLock
            }
            val current = _uiState.value.pttState
            if (current !is PttState.RequestingTx || current.txSessionId != expectedSessionId) {
                return@withLock
            }

            val startedAt = clockMs()
            _uiState.update {
                it.copy(
                    pttState = PttState.Transmitting(
                        txSessionId = expectedSessionId,
                        startedAtMs = startedAt,
                        remainingSeconds = MAX_TX_SECONDS
                    )
                )
            }

            activeTransport?.openAudioStream()
            audioPipeline.playCue(CueTone.TX_GRANT)

            val micStarted = audioPipeline.startTransmit { opusBytes ->
                // Encrypt & ship 20ms Opus frame
                val wire = try {
                    if (channelKey.isWiped || identity.isWiped) return@startTransmit
                    val pkt = RadioPacket(
                        channelId = channelKey.channelId,
                        type = PacketType.AUDIO_FRAME,
                        senderId = identity.ephemeralId,
                        sequence = sequenceCounter.incrementAndGet(),
                        timestampMs = clockMs(),
                        payload = PacketPayload.AudioFrame(
                            txSessionId = expectedSessionId,
                            opusData = opusBytes
                        )
                    )
                    PacketCodec.encodeEncrypted(pkt, channelKey, cipher)
                } catch (_: Exception) {
                    return@startTransmit
                } finally {
                    opusBytes.fill(0)
                }
                activeTransport?.sendAudioFrame(wire)
            }

            if (!micStarted) {
                abortActivePttLocked(sendTxEnd = true)
                audioPipeline.playCue(CueTone.FLOOR_BUSY)
                return@withLock
            }

            // Enforce 30-second max continuous transmit safety timer
            txTimeoutJob?.cancel()
            txTimeoutJob = scope.launch {
                for (remaining in (MAX_TX_SECONDS - 1) downTo 0) {
                    delay(1_000L)
                    stateMutex.withLock {
                        val state = _uiState.value.pttState
                        if (state !is PttState.Transmitting || state.txSessionId != expectedSessionId) {
                            return@launch
                        }
                        if (remaining <= 0) {
                            pttHeldByUser = false
                            abortActivePttLocked(sendTxEnd = true)
                            audioPipeline.playCue(CueTone.TX_TIMEOUT)
                            return@launch
                        } else {
                            _uiState.update {
                                it.copy(pttState = state.copy(remainingSeconds = remaining))
                            }
                        }
                    }
                }
            }
        }
    }

    private suspend fun handleIncomingWireBytes(wireBytes: ByteArray) {
        val packet = try {
            stateMutex.withLock {
                if (_uiState.value.isWiped || channelKey.isWiped) return
                PacketCodec.decodeAndDecrypt(
                    wireBytes = wireBytes,
                    expectedChannelId = channelKey.channelId,
                    channelKey = channelKey,
                    cipher = cipher
                )
            }
        } catch (_: PacketAuthException) {
            // Wrong PIN, wrong channel, or tampered packet -> drop silently
            return
        } catch (_: Exception) {
            return
        }

        if (packet.senderId == identity.ephemeralId) return
        if (!replayWindow.accept(packet.senderId, packet.sequence)) return

        stateMutex.withLock {
            if (_uiState.value.isWiped || packet.channelId != channelKey.channelId) return@withLock
            val now = clockMs()

            when (val payload = packet.payload) {
                is PacketPayload.Heartbeat -> {
                    recordPeerLocked(packet.senderId, payload.callsign, now)
                }

                is PacketPayload.TxStart -> {
                    recordPeerLocked(packet.senderId, payload.callsign, now)
                    handleRemoteTxStartLocked(packet, payload, now)
                }

                is PacketPayload.AudioFrame -> {
                    activePeers[packet.senderId]?.let { existing ->
                        activePeers[packet.senderId] = existing.copy(lastSeenMs = now)
                    }
                    handleRemoteAudioFrameLocked(packet, payload, now)
                }

                is PacketPayload.TxEnd -> {
                    handleRemoteTxEndLocked(packet, payload)
                }
            }
        }
    }

    private suspend fun handleRemoteTxStartLocked(
        packet: RadioPacket,
        payload: PacketPayload.TxStart,
        now: Long
    ) {
        when (val current = _uiState.value.pttState) {
            PttState.Idle -> {
                enterReceivingLocked(packet.senderId, payload.callsign, payload.txSessionId, now)
            }

            is PttState.RequestingTx -> {
                // Deterministic collision arbitration: earlier timestamp wins; tie breaks on lower senderId
                val remoteWins = packet.timestampMs < current.requestedAtMs ||
                    (packet.timestampMs == current.requestedAtMs && packet.senderId < identity.ephemeralId)
                if (remoteWins) {
                    txRequestJob?.cancel()
                    txRequestJob = null
                    audioPipeline.playCue(CueTone.FLOOR_BUSY)
                    enterReceivingLocked(packet.senderId, payload.callsign, payload.txSessionId, now)
                }
            }

            is PttState.Receiving -> {
                if (current.speakerSenderId == packet.senderId) {
                    _uiState.update {
                        it.copy(
                            pttState = current.copy(
                                speakerCallsign = payload.callsign,
                                txSessionId = payload.txSessionId,
                                lastFrameAtMs = now
                            )
                        )
                    }
                    resetRxWatchdogLocked(payload.txSessionId)
                }
            }

            is PttState.Transmitting -> {
                // Local device already holds active floor; ignore concurrent request
            }
        }
    }

    private fun handleRemoteAudioFrameLocked(
        packet: RadioPacket,
        payload: PacketPayload.AudioFrame,
        now: Long
    ) {
        when (val current = _uiState.value.pttState) {
            PttState.Idle -> {
                // Missed TX_START over lossy UDP: seamlessly latch into RECEIVING
                val callsign = activePeers[packet.senderId]?.callsign ?: "NODE-PEER"
                enterReceivingLocked(packet.senderId, callsign, payload.txSessionId, now)
                audioPipeline.enqueueReceivedOpus(packet.sequence, payload.opusData)
            }

            is PttState.Receiving -> {
                if (current.speakerSenderId == packet.senderId && current.txSessionId == payload.txSessionId) {
                    _uiState.update { it.copy(pttState = current.copy(lastFrameAtMs = now)) }
                    audioPipeline.enqueueReceivedOpus(packet.sequence, payload.opusData)
                    resetRxWatchdogLocked(payload.txSessionId)
                }
            }

            else -> Unit
        }
    }

    private fun handleRemoteTxEndLocked(
        packet: RadioPacket,
        payload: PacketPayload.TxEnd
    ) {
        val current = _uiState.value.pttState
        if (current is PttState.Receiving &&
            current.speakerSenderId == packet.senderId &&
            current.txSessionId == payload.txSessionId
        ) {
            exitReceivingLocked()
        }
    }

    private fun enterReceivingLocked(
        speakerSenderId: Long,
        speakerCallsign: String,
        txSessionId: Long,
        now: Long
    ) {
        audioPipeline.startReceive()
        _uiState.update {
            it.copy(
                pttState = PttState.Receiving(
                    speakerSenderId = speakerSenderId,
                    speakerCallsign = speakerCallsign,
                    txSessionId = txSessionId,
                    lastFrameAtMs = now
                )
            )
        }
        resetRxWatchdogLocked(txSessionId)
    }

    private fun exitReceivingLocked() {
        rxWatchdogJob?.cancel()
        rxWatchdogJob = null
        audioPipeline.stopReceive()
        _uiState.update { it.copy(pttState = PttState.Idle) }
    }

    private fun resetRxWatchdogLocked(expectedTxSessionId: Long) {
        rxWatchdogJob?.cancel()
        rxWatchdogJob = scope.launch {
            delay(RX_SILENCE_TIMEOUT_MS)
            stateMutex.withLock {
                val current = _uiState.value.pttState
                if (current is PttState.Receiving && current.txSessionId == expectedTxSessionId) {
                    exitReceivingLocked()
                }
            }
        }
    }

    private suspend fun abortActivePttLocked(sendTxEnd: Boolean) {
        txRequestJob?.cancel()
        txRequestJob = null
        txTimeoutJob?.cancel()
        txTimeoutJob = null
        rxWatchdogJob?.cancel()
        rxWatchdogJob = null

        val current = _uiState.value.pttState
        audioPipeline.stopTransmit()
        audioPipeline.stopReceive()
        activeTransport?.closeAudioStream()

        if (sendTxEnd) {
            val sessionId = when (current) {
                is PttState.RequestingTx -> current.txSessionId
                is PttState.Transmitting -> current.txSessionId
                else -> null
            }
            if (sessionId != null) {
                sendPacketLocked(
                    type = PacketType.TX_END,
                    payload = PacketPayload.TxEnd(sessionId),
                    isAudio = false
                )
            }
        }

        _uiState.update { it.copy(pttState = PttState.Idle) }
    }

    private suspend fun startTransportLocked(mode: TransportMode, channelId: Int) {
        val transport = transportProvider(mode)
        activeTransport = transport

        transportStateJob = scope.launch {
            transport.state.collect { tState ->
                _uiState.update { it.copy(transportState = tState) }
            }
        }
        transportRxJob = scope.launch {
            transport.incomingPackets.collect { wire ->
                handleIncomingWireBytes(wire)
            }
        }

        transport.start(
            channelId = channelId,
            localSenderId = identity.ephemeralId,
            callsign = identity.callsign
        )
    }

    private suspend fun stopTransportLocked() {
        transportStateJob?.cancel()
        transportRxJob?.cancel()
        transportStateJob = null
        transportRxJob = null

        val old = activeTransport
        activeTransport = null
        if (old != null) {
            old.stop()
            old.wipeMemory()
        }
    }

    private fun startHeartbeatLoopLocked() {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            while (isActive) {
                stateMutex.withLock {
                    if (!_uiState.value.isWiped) {
                        pruneStalePeersLocked(clockMs())
                        if (_uiState.value.pttState !is PttState.Transmitting) {
                            sendHeartbeatLocked()
                        }
                    }
                }
                delay(HEARTBEAT_INTERVAL_MS)
            }
        }
    }

    private suspend fun sendHeartbeatLocked() {
        sendPacketLocked(
            type = PacketType.HEARTBEAT,
            payload = PacketPayload.Heartbeat(identity.callsign),
            isAudio = false
        )
    }

    private suspend fun sendPacketLocked(
        type: PacketType,
        payload: PacketPayload,
        isAudio: Boolean
    ) {
        val transport = activeTransport ?: return
        if (channelKey.isWiped || identity.isWiped) return
        val packet = RadioPacket(
            channelId = channelKey.channelId,
            type = type,
            senderId = identity.ephemeralId,
            sequence = sequenceCounter.incrementAndGet(),
            timestampMs = clockMs(),
            payload = payload
        )
        val wire = PacketCodec.encodeEncrypted(packet, channelKey, cipher)
        if (isAudio) {
            transport.sendAudioFrame(wire)
        } else {
            transport.sendControl(wire)
        }
    }

    private fun recordPeerLocked(senderId: Long, callsign: String, now: Long) {
        activePeers[senderId] = PeerInfo(senderId, callsign, now)
        publishPeersLocked()
    }

    private fun pruneStalePeersLocked(now: Long) {
        val cutoff = now - PEER_EXPIRY_MS
        var changed = false
        val iter = activePeers.entries.iterator()
        while (iter.hasNext()) {
            if (iter.next().value.lastSeenMs < cutoff) {
                iter.remove()
                changed = true
            }
        }
        if (changed) {
            publishPeersLocked()
        }
    }

    private fun publishPeersLocked() {
        val sorted = activePeers.values.sortedBy { it.callsign }
        _uiState.update { it.copy(peers = sorted) }
    }

    companion object {
        const val MAX_TX_SECONDS = 30
        const val COLLISION_WINDOW_MS = 120L
        const val RX_SILENCE_TIMEOUT_MS = 1_500L
        const val HEARTBEAT_INTERVAL_MS = 2_500L
        const val PEER_EXPIRY_MS = 9_000L
    }
}
