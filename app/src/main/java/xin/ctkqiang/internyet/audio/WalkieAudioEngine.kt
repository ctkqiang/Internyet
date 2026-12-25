package xin.ctkqiang.internyet.audio

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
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
 * All audio buffers live strictly in RAM and are zeroed when stopped or wiped.
 */
class WalkieAudioEngine : AudioPipeline {

    private val codec = OpusCodec()
    private val jitterBuffer = JitterBuffer()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var volumeGain: Float = 0.85f

    @Volatile
    private var squelchLevel: Float = 0.15f

    @Volatile
    private var micMuted: Boolean = false

    private var recordJob: Job? = null
    private var playbackJob: Job? = null
    private var audioRecord: AudioRecord? = null
    private var audioTrack: AudioTrack? = null
    private val trackLock = Any()

    override fun setVolume(volume: Float) {
        volumeGain = volume.coerceIn(0f, 1f)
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
                writeToTrack(samples, applySquelch = false)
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
        if (minBufBytes <= 0) return false

        val frameBytes = AudioConfig.FRAME_SIZE_SAMPLES * 2
        val bufferBytes = maxOf(minBufBytes, frameBytes * 4)

        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                AudioConfig.SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferBytes
            )
        } catch (_: Exception) {
            return false
        }

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            return false
        }

        audioRecord = recorder
        try {
            recorder.startRecording()
        } catch (_: Exception) {
            recorder.release()
            audioRecord = null
            return false
        }

        recordJob = scope.launch {
            val pcmFrame = ShortArray(AudioConfig.FRAME_SIZE_SAMPLES)
            try {
                while (isActive && recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    var offset = 0
                    while (offset < pcmFrame.size && isActive) {
                        val read = recorder.read(pcmFrame, offset, pcmFrame.size - offset)
                        if (read <= 0) break
                        offset += read
                    }
                    if (offset < pcmFrame.size) continue

                    if (micMuted) {
                        pcmFrame.fill(0)
                    }

                    val opus = codec.encode(pcmFrame)
                    if (opus != null) {
                        onEncodedOpusFrame(opus)
                    }
                }
            } finally {
                pcmFrame.fill(0)
            }
        }
        return true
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
        ensureAudioTrack()

        playbackJob = scope.launch {
            var consecutiveEmpty = 0
            while (isActive) {
                when (val result = jitterBuffer.pop()) {
                    is JitterBuffer.PopResult.Frame -> {
                        consecutiveEmpty = 0
                        val pcm = codec.decode(result.opusData)
                        result.opusData.fill(0)
                        if (pcm != null) {
                            try {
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
        }
    }

    override fun enqueueReceivedOpus(sequence: Int, opusData: ByteArray) {
        jitterBuffer.push(sequence, opusData)
    }

    override fun stopReceive() {
        playbackJob?.cancel()
        playbackJob = null
        jitterBuffer.clear()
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
        if (minBuf <= 0) return null

        val frameBytes = AudioConfig.FRAME_SIZE_SAMPLES * 2
        val bufferBytes = maxOf(minBuf, frameBytes * 4)

        val track = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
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
                .build()
        } catch (_: Exception) {
            return null
        }

        if (track.state != AudioTrack.STATE_INITIALIZED) {
            track.release()
            return null
        }

        track.play()
        audioTrack = track
        track
    }

    private fun writeToTrack(samples: ShortArray, applySquelch: Boolean) {
        val track = ensureAudioTrack() ?: return

        if (applySquelch && squelchLevel > 0.01f) {
            val rms = computeRms(samples)
            // Squelch threshold maps 0..1 to 0..2400 PCM RMS units
            val threshold = squelchLevel * 2400.0
            if (rms < threshold) {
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
}
