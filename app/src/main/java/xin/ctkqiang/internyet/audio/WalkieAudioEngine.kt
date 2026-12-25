package xin.ctkqiang.internyet.audio

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.sqrt

/**
 * Abstraction for the audio capture/playback pipeline so PTT floor control can be tested cleanly.
 */
interface AudioPipeline {
    fun setVolume(volume: Float)
    fun setSquelch(squelch: Float)
    fun setMicMuted(muted: Boolean)
    fun playCue(tone: CueTone)
    fun startTransmit(onEncodedOpusFrame: suspend (ByteArray) -> Unit): Boolean
    fun stopTransmit()
    fun startReceive()
    fun enqueueReceivedOpus(sequence: Int, opusData: ByteArray)
    fun stopReceive()
    fun wipeAndRelease()
}

/**
 * Full 16 kHz mono 16-bit PCM + 20 ms Opus AudioRecord/AudioTrack walkie-talkie engine.
 *
 * Key Android audio routing fixes:
 * - Uses `USAGE_MEDIA` + `CONTENT_TYPE_SPEECH` so playback routes loudly to the device
 *   loudspeaker (or connected headset/BT) rather than the quiet phone earpiece.
 * - Uses `AudioSource.MIC` (falling back to `VOICE_COMMUNICATION`) to avoid aggressive HAL
 *   AEC suppression in half-duplex PTT mode.
 * - Pads short cues / RX tails to flush the AudioTrack streaming ring buffer immediately.
 * - All PCM buffers live strictly in RAM and are zeroed when stopped or wiped.
 */
class WalkieAudioEngine : AudioPipeline {

    private val codec = OpusCodec()
    private val jitterBuffer = JitterBuffer(targetDepthFrames = 2, maxDepthFrames = 12)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var volumeGain: Float = 1.0f

    @Volatile
    private var squelchLevel: Float = 0.0f

    @Volatile
    private var micMuted: Boolean = false

    private var squelchHangoverFrames: Int = 0
    private var recordJob: Job? = null
    private var playbackJob: Job? = null
    private var audioRecord: AudioRecord? = null
    private var audioTrack: AudioTrack? = null
    private var trackBufferSamples: Int = AudioConfig.FRAME_SIZE_SAMPLES * 4
    private val trackLock = Any()

    override fun setVolume(volume: Float) {
        volumeGain = volume.coerceIn(0f, 1f)
        synchronized(trackLock) {
            try {
                audioTrack?.setVolume(volumeGain)
            } catch (_: Exception) {
            }
        }
    }

    override fun setSquelch(squelch: Float) {
        squelchLevel = squelch.coerceIn(0f, 1f)
    }

    override fun setMicMuted(muted: Boolean) {
        micMuted = muted
    }

    override fun playCue(tone: CueTone) {
        scope.launch {
            val samples = ToneGenerator.synthesize(tone)
            try {
                // Ensure total samples written >= AudioTrack ring buffer so AudioFlinger starts playing immediately
                val padded = padToTrackBuffer(samples)
                try {
                    writeToTrack(padded, applySquelch = false)
                } finally {
                    if (padded !== samples) padded.fill(0)
                }
            } finally {
                samples.fill(0)
            }
        }
    }

    @SuppressLint("MissingPermission")
    override fun startTransmit(onEncodedOpusFrame: suspend (ByteArray) -> Unit): Boolean {
        stopTransmit()
        codec.resetEncoder()

        val minBufBytes = AudioRecord.getMinBufferSize(
            AudioConfig.SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBufBytes <= 0) {
            Log.e(TAG, "AudioRecord.getMinBufferSize failed: $minBufBytes")
            return false
        }

        val frameBytes = AudioConfig.FRAME_SIZE_SAMPLES * 2
        val bufferBytes = maxOf(minBufBytes, frameBytes * 4)

        val recorder = createAudioRecord(bufferBytes)
        if (recorder == null) {
            Log.e(TAG, "Failed to initialize AudioRecord")
            return false
        }

        audioRecord = recorder
        try {
            recorder.startRecording()
        } catch (e: Exception) {
            Log.e(TAG, "AudioRecord.startRecording failed", e)
            recorder.release()
            audioRecord = null
            return false
        }

        Log.d(TAG, "TX AudioRecord started (rate=${AudioConfig.SAMPLE_RATE_HZ}, bufBytes=$bufferBytes)")

        recordJob = scope.launch {
            val pcmFrame = ShortArray(AudioConfig.FRAME_SIZE_SAMPLES)
            var frameCount = 0
            try {
                while (isActive && recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    var offset = 0
                    while (offset < pcmFrame.size && isActive) {
                        val read = recorder.read(pcmFrame, offset, pcmFrame.size - offset)
                        if (read <= 0) {
                            Log.w(TAG, "AudioRecord.read returned $read")
                            break
                        }
                        offset += read
                    }
                    if (offset < pcmFrame.size) continue

                    if (micMuted) {
                        pcmFrame.fill(0)
                    } else {
                        // Gentle 1.5x voice pre-gain with clamp so normal speaking distance sounds crisp
                        for (i in pcmFrame.indices) {
                            val boosted = (pcmFrame[i] * 1.5f).toInt()
                                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                            pcmFrame[i] = boosted.toShort()
                        }
                    }

                    val opus = codec.encode(pcmFrame)
                    if (opus != null) {
                        frameCount++
                        if (frameCount == 1) {
                            Log.d(TAG, "TX first Opus frame encoded (${opus.size} bytes)")
                        }
                        onEncodedOpusFrame(opus)
                    }
                }
            } finally {
                pcmFrame.fill(0)
                Log.d(TAG, "TX AudioRecord stopped after $frameCount frames")
            }
        }
        return true
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecord(bufferBytes: Int): AudioRecord? {
        val sources = intArrayOf(
            MediaRecorder.AudioSource.MIC,
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            MediaRecorder.AudioSource.DEFAULT
        )
        for (source in sources) {
            val rec = try {
                AudioRecord(
                    source,
                    AudioConfig.SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferBytes
                )
            } catch (_: Exception) {
                null
            }
            if (rec != null && rec.state == AudioRecord.STATE_INITIALIZED) {
                return rec
            }
            rec?.release()
        }
        return null
    }

    override fun stopTransmit() {
        recordJob?.cancel()
        recordJob = null
        val rec = audioRecord
        audioRecord = null
        if (rec != null) {
            try {
                if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    rec.stop()
                }
            } catch (_: Exception) {
            }
            try {
                rec.release()
            } catch (_: Exception) {
            }
        }
    }

    override fun startReceive() {
        stopReceive()
        jitterBuffer.clear()
        codec.resetDecoder()
        squelchHangoverFrames = 0
        ensureAudioTrack()
        Log.d(TAG, "RX AudioTrack playback loop started")

        playbackJob = scope.launch {
            var consecutiveEmpty = 0
            var playedFrames = 0
            while (isActive) {
                when (val result = jitterBuffer.pop()) {
                    is JitterBuffer.PopResult.Frame -> {
                        consecutiveEmpty = 0
                        val pcm = codec.decode(result.opusData)
                        result.opusData.fill(0)
                        if (pcm != null) {
                            try {
                                playedFrames++
                                if (playedFrames == 1) {
                                    Log.d(TAG, "RX first Opus frame decoded (${pcm.size} samples)")
                                }
                                writeToTrack(pcm, applySquelch = true)
                            } finally {
                                pcm.fill(0)
                            }
                        }
                    }

                    JitterBuffer.PopResult.Missing -> {
                        consecutiveEmpty = 0
                        val concealed = codec.decodePlc()
                        if (concealed != null) {
                            try {
                                writeToTrack(concealed, applySquelch = true)
                            } finally {
                                concealed.fill(0)
                            }
                        }
                    }

                    JitterBuffer.PopResult.Waiting -> {
                        delay(10L)
                    }

                    JitterBuffer.PopResult.Empty -> {
                        consecutiveEmpty++
                        delay(if (consecutiveEmpty < 5) 10L else 20L)
                    }
                }
            }
            Log.d(TAG, "RX playback loop ended after $playedFrames frames")
        }
    }

    override fun enqueueReceivedOpus(sequence: Int, opusData: ByteArray) {
        jitterBuffer.push(sequence, opusData)
    }

    override fun stopReceive() {
        playbackJob?.cancel()
        playbackJob = null
        jitterBuffer.clear()
        // Flush any tail silence so last syllable plays cleanly without stale residue
        val tail = ShortArray(AudioConfig.FRAME_SIZE_SAMPLES * 2)
        try {
            writeToTrack(tail, applySquelch = false)
        } catch (_: Exception) {
        } finally {
            tail.fill(0)
        }
    }

    override fun wipeAndRelease() {
        stopTransmit()
        stopReceive()
        codec.wipe()
        synchronized(trackLock) {
            val track = audioTrack
            audioTrack = null
            if (track != null) {
                try {
                    track.pause()
                    track.flush()
                    track.stop()
                } catch (_: Exception) {
                }
                try {
                    track.release()
                } catch (_: Exception) {
                }
            }
        }
        scope.cancel()
    }

    private fun ensureAudioTrack(): AudioTrack? = synchronized(trackLock) {
        val existing = audioTrack
        if (existing != null && existing.state == AudioTrack.STATE_INITIALIZED) {
            if (existing.playState != AudioTrack.PLAYSTATE_PLAYING) {
                try {
                    existing.play()
                } catch (_: Exception) {
                }
            }
            return existing
        }

        val minBuf = AudioTrack.getMinBufferSize(
            AudioConfig.SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) {
            Log.e(TAG, "AudioTrack.getMinBufferSize failed: $minBuf")
            return null
        }

        val frameBytes = AudioConfig.FRAME_SIZE_SAMPLES * 2
        val bufferBytes = maxOf(minBuf, frameBytes * 4)
        trackBufferSamples = (bufferBytes / 2).coerceAtLeast(AudioConfig.FRAME_SIZE_SAMPLES * 4)

        val builder = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    // USAGE_MEDIA routes to the main loudspeaker (or headset/BT), never the quiet earpiece
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(AudioConfig.SAMPLE_RATE_HZ)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(bufferBytes)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
        }

        val track = try {
            builder.build()
        } catch (e: Exception) {
            Log.e(TAG, "AudioTrack.Builder.build failed", e)
            return null
        }

        if (track.state != AudioTrack.STATE_INITIALIZED) {
            Log.e(TAG, "AudioTrack not initialized: state=${track.state}")
            track.release()
            return null
        }

        track.setVolume(volumeGain)
        track.play()
        audioTrack = track
        Log.d(TAG, "AudioTrack initialized (rate=${AudioConfig.SAMPLE_RATE_HZ}, bufBytes=$bufferBytes)")
        track
    }

    private fun padToTrackBuffer(samples: ShortArray): ShortArray {
        val minSamples = trackBufferSamples
        if (samples.size >= minSamples) return samples
        return ShortArray(minSamples).also { padded ->
            System.arraycopy(samples, 0, padded, 0, samples.size)
        }
    }

    private fun writeToTrack(samples: ShortArray, applySquelch: Boolean) {
        val track = ensureAudioTrack() ?: return

        if (applySquelch && squelchLevel > 0.01f) {
            val rms = computeRms(samples)
            // Gentle squelch range 0..900 RMS with 300ms (15-frame) hangover so words don't clip
            val threshold = squelchLevel * 900.0
            if (rms >= threshold) {
                squelchHangoverFrames = 15
            } else if (squelchHangoverFrames > 0) {
                squelchHangoverFrames--
            } else {
                samples.fill(0)
            }
        }

        val gain = volumeGain
        if (gain < 0.99f) {
            for (i in samples.indices) {
                samples[i] = (samples[i] * gain).toInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    .toShort()
            }
        }

        synchronized(trackLock) {
            if (track.state == AudioTrack.STATE_INITIALIZED) {
                if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                    try {
                        track.play()
                    } catch (_: Exception) {
                    }
                }
                track.write(samples, 0, samples.size, AudioTrack.WRITE_BLOCKING)
            }
        }
    }

    private fun computeRms(samples: ShortArray): Double {
        if (samples.isEmpty()) return 0.0
        var sumSq = 0.0
        for (s in samples) {
            val v = s.toDouble()
            sumSq += v * v
        }
        return sqrt(sumSq / samples.size)
    }

    companion object {
        private const val TAG = "InterNyetAudio"
    }
}
