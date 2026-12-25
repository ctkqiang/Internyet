package xin.ctkqiang.internyet.audio

object AudioConfig {
    const val SAMPLE_RATE_HZ = 16_000
    const val CHANNELS = 1
    const val FRAME_DURATION_MS = 20
    const val FRAME_SIZE_SAMPLES = (SAMPLE_RATE_HZ * FRAME_DURATION_MS) / 1_000 // 320 samples
    const val OPUS_BITRATE_BPS = 20_000 // 20 kbps (within 16-24 kbps VoIP target)
    const val OPUS_COMPLEXITY = 5
    const val MAX_OPUS_FRAME_BYTES = 512
}
