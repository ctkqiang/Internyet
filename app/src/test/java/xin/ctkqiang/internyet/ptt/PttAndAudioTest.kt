package xin.ctkqiang.internyet.ptt

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import xin.ctkqiang.internyet.audio.AudioConfig
import xin.ctkqiang.internyet.audio.AudioPipeline
import xin.ctkqiang.internyet.audio.CueTone
import xin.ctkqiang.internyet.audio.JitterBuffer
import xin.ctkqiang.internyet.audio.OpusCodec
import xin.ctkqiang.internyet.crypto.ChannelKeyDerivation
import xin.ctkqiang.internyet.crypto.PacketCipher
import xin.ctkqiang.internyet.protocol.PacketCodec
import xin.ctkqiang.internyet.protocol.PacketPayload
import xin.ctkqiang.internyet.protocol.PacketType
import xin.ctkqiang.internyet.protocol.RadioPacket
import xin.ctkqiang.internyet.transport.LocalNetworkGuard
import xin.ctkqiang.internyet.transport.LocalTransport
import xin.ctkqiang.internyet.transport.TransportMode
import xin.ctkqiang.internyet.transport.TransportState
import java.net.InetAddress
import kotlin.math.PI
import kotlin.math.sin

@OptIn(ExperimentalCoroutinesApi::class)
class PttAndAudioTest {

    @Test
    fun `opus codec encodes and decodes 20ms 16kHz mono voice frame cleanly`() {
        val codec = OpusCodec()
        val pcm = ShortArray(AudioConfig.FRAME_SIZE_SAMPLES) { i ->
            (sin(2.0 * PI * 440.0 * i / AudioConfig.SAMPLE_RATE_HZ) * 12000).toInt().toShort()
        }

        val encoded = codec.encode(pcm)
        assertNotNull(encoded)
        assertTrue("Opus 20ms @ 20kbps should be compact", encoded!!.size in 2..160)

        val decoded = codec.decode(encoded)
        assertNotNull(decoded)
        assertEquals(AudioConfig.FRAME_SIZE_SAMPLES, decoded!!.size)

        val plc = codec.decodePlc()
        assertNotNull(plc)
        assertEquals(AudioConfig.FRAME_SIZE_SAMPLES, plc!!.size)
        codec.wipe()
    }

    @Test
    fun `jitter buffer reorders out-of-order frames and signals PLC on gaps`() {
        val jb = JitterBuffer(targetDepthFrames = 3, maxDepthFrames = 10)
        jb.push(12, byteArrayOf(12))
        jb.push(10, byteArrayOf(10))
        assertEquals(JitterBuffer.PopResult.Waiting, jb.pop())

        // Push seq 13 -> primed (3 frames: 10, 12, 13; seq 11 missing)
        jb.push(13, byteArrayOf(13))

        val r10 = jb.pop()
        assertTrue(r10 is JitterBuffer.PopResult.Frame && (r10 as JitterBuffer.PopResult.Frame).opusData[0] == 10.toByte())
        assertEquals(JitterBuffer.PopResult.Missing, jb.pop()) // seq 11 missing -> PLC
        val r12 = jb.pop()
        assertTrue(r12 is JitterBuffer.PopResult.Frame && (r12 as JitterBuffer.PopResult.Frame).opusData[0] == 12.toByte())
        val r13 = jb.pop()
        assertTrue(r13 is JitterBuffer.PopResult.Frame && (r13 as JitterBuffer.PopResult.Frame).opusData[0] == 13.toByte())
        jb.clear()
    }

    @Test
    fun `local network guard allows RFC1918 and multicast while blocking public internet IPs`() {
        assertTrue(LocalNetworkGuard.isStrictlyLocalAddress(InetAddress.getByName("192.168.43.1")))
        assertTrue(LocalNetworkGuard.isStrictlyLocalAddress(InetAddress.getByName("10.0.0.5")))
        assertTrue(LocalNetworkGuard.isStrictlyLocalAddress(InetAddress.getByName("172.16.10.2")))
        assertTrue(LocalNetworkGuard.isStrictlyLocalAddress(InetAddress.getByName("239.73.78.1")))
        assertTrue(LocalNetworkGuard.isStrictlyLocalAddress(InetAddress.getByName("255.255.255.255")))
        assertTrue(LocalNetworkGuard.isStrictlyLocalAddress(InetAddress.getByName("127.0.0.1")))

        assertFalse(LocalNetworkGuard.isStrictlyLocalAddress(InetAddress.getByName("8.8.8.8")))
        assertFalse(LocalNetworkGuard.isStrictlyLocalAddress(InetAddress.getByName("1.1.1.1")))
        assertFalse(LocalNetworkGuard.isStrictlyLocalAddress(InetAddress.getByName("142.250.190.46")))
    }

    @Test
    fun `ptt controller enforces 30s safety timer and rejects wrong-PIN peers`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fakeTransport = FakeTransport()
        val fakeAudio = FakeAudioPipeline()
        val controller = PttController(
            transportProvider = { fakeTransport },
            audioPipeline = fakeAudio,
            isNearbySupported = false,
            ioDispatcher = dispatcher,
            clockMs = { testScheduler.currentTime + 1_000L }
        )

        controller.start()
        runCurrent()

        // Inject a heartbeat encrypted with a WRONG PIN -> must be ignored
        val wrongKey = ChannelKeyDerivation.derive(1, "wrong-secret")
        val cipher = PacketCipher()
        val badWire = PacketCodec.encodeEncrypted(
            RadioPacket(1, PacketType.HEARTBEAT, 999L, 1, 1_000L, PacketPayload.Heartbeat("NODE-BAD1")),
            wrongKey,
            cipher
        )
        fakeTransport.emitIncoming(badWire)
        runCurrent()
        assertEquals(0, controller.uiState.value.peers.size)

        // Inject a heartbeat encrypted with the matching OPEN channel key -> peer appears
        val openKey = ChannelKeyDerivation.derive(1, "")
        val goodWire = PacketCodec.encodeEncrypted(
            RadioPacket(1, PacketType.HEARTBEAT, 888L, 1, 1_000L, PacketPayload.Heartbeat("NODE-OK01")),
            openKey,
            cipher
        )
        fakeTransport.emitIncoming(goodWire)
        runCurrent()
        assertEquals(1, controller.uiState.value.peers.size)
        assertEquals("NODE-OK01", controller.uiState.value.peers.first().callsign)

        // Hold PTT -> enters REQUESTING_TX then TRANSMITTING after collision window
        controller.onPttPressed()
        runCurrent()
        assertTrue(controller.uiState.value.pttState is PttState.RequestingTx)

        advanceTimeBy(PttController.COLLISION_WINDOW_MS + 10)
        runCurrent()
        assertTrue(controller.uiState.value.pttState is PttState.Transmitting)
        assertTrue(fakeAudio.cues.contains(CueTone.TX_GRANT))

        // Hold for full 30 seconds -> safety cutoff returns to IDLE and plays TX_TIMEOUT
        advanceTimeBy(PttController.MAX_TX_SECONDS * 1_000L + 100)
        runCurrent()
        assertEquals(PttState.Idle, controller.uiState.value.pttState)
        assertTrue(fakeAudio.cues.contains(CueTone.TX_TIMEOUT))

        controller.wipeAndShutdown()
        assertTrue(controller.uiState.value.isWiped)
        wrongKey.wipe()
        openKey.wipe()
    }

    private class FakeTransport : LocalTransport {
        override val mode: TransportMode = TransportMode.HOTSPOT_UDP
        private val _state = MutableStateFlow<TransportState>(TransportState.Stopped)
        override val state: StateFlow<TransportState> = _state.asStateFlow()
        private val _incoming = MutableSharedFlow<ByteArray>(extraBufferCapacity = 64)
        override val incomingPackets: SharedFlow<ByteArray> = _incoming.asSharedFlow()
        private val _peers = MutableStateFlow(0)
        override val transportPeerCount: StateFlow<Int> = _peers.asStateFlow()

        override suspend fun start(channelId: Int, localSenderId: Long, callsign: String) {
            _state.value = TransportState.Active
        }

        override suspend fun stop() {
            _state.value = TransportState.Stopped
        }

        override suspend fun sendControl(wirePacket: ByteArray): Boolean = true
        override suspend fun sendAudioFrame(wirePacket: ByteArray): Boolean = true
        override fun wipeMemory() = Unit

        fun emitIncoming(wire: ByteArray) {
            _incoming.tryEmit(wire)
        }
    }

    private class FakeAudioPipeline : AudioPipeline {
        val cues = mutableListOf<CueTone>()
        override fun setVolume(volume: Float) = Unit
        override fun setSquelch(squelch: Float) = Unit
        override fun setMicMuted(muted: Boolean) = Unit
        override fun playCue(tone: CueTone) {
            cues.add(tone)
        }
        override fun startTransmit(onEncodedOpusFrame: suspend (ByteArray) -> Unit): Boolean = true
        override fun stopTransmit() = Unit
        override fun startReceive() = Unit
        override fun enqueueReceivedOpus(sequence: Int, opusData: ByteArray) = Unit
        override fun stopReceive() = Unit
        override fun wipeAndRelease() = Unit
    }
}
