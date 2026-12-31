package app.malgyeol.core.audio

/** 부호 있는 16비트 리틀엔디언 PCM. 이 앱이 디스크에 쓰는 유일한 표본 형식이다. */
data class PcmFormat(val sampleRateHz: Int, val channels: Int = 1) {
    init {
        require(sampleRateHz > 0) { "표본율은 양수여야 한다: $sampleRateHz" }
        require(channels > 0) { "채널 수는 양수여야 한다: $channels" }
    }

    val frameBytes: Int get() = channels * BYTES_PER_SAMPLE
    val bytesPerSecond: Int get() = sampleRateHz * frameBytes

    fun framesToMillis(frames: Long): Long = frames * 1000 / sampleRateHz
    fun millisToFrames(millis: Long): Long = millis * sampleRateHz / 1000

    companion object {
        const val BYTES_PER_SAMPLE = 2
        const val BITS_PER_SAMPLE = 16
    }
}
