package app.malgyeol.core.audio.capture

import app.malgyeol.core.audio.PcmFormat

/**
 * 받은 표본 수가 흐른 시간보다 모자라는지 본다.
 *
 * AudioRecord 는 안쪽 버퍼가 넘쳐도 알려 주지 않는다. 그래서 시계와 표본 수의 차이를 재고,
 * 그 차이가 한 번 벌어진 뒤 돌아오지 않으면 그만큼 잃었다고 본다. 잠깐 밀렸다 한꺼번에 들어오는
 * 것과 구별하려고 구간마다 가장 작은 차이만 견준다. 기기 시계의 느린 어긋남은 구간이 짧아 걸리지 않는다.
 */
internal class DropDetector(
    private val format: PcmFormat,
    private val windowNanos: Long = 5_000_000_000,
    private val thresholdMillis: Long = 150,
) {
    private var startedAt = 0L
    private var frames = 0L
    private var windowEndsAt = 0L
    private var windowMinLag = Long.MAX_VALUE
    private var settledLag: Long? = null

    /** 새로 잃은 것이 드러나면 그 길이(ms), 아니면 0. */
    fun onFrames(nowNanos: Long, count: Int): Long {
        if (frames == 0L) {
            startedAt = nowNanos - count * NANOS_PER_SECOND / format.sampleRateHz
            windowEndsAt = nowNanos + windowNanos
        }
        frames += count
        val lag = (nowNanos - startedAt) / NANOS_PER_MILLI - format.framesToMillis(frames)
        windowMinLag = minOf(windowMinLag, lag)
        if (nowNanos < windowEndsAt) return 0

        val previous = settledLag
        settledLag = windowMinLag
        windowMinLag = Long.MAX_VALUE
        windowEndsAt = nowNanos + windowNanos
        val grown = if (previous == null) 0 else settledLag!! - previous
        return if (grown >= thresholdMillis) grown else 0
    }

    /** 일시정지처럼 일부러 끊은 뒤에 부른다. */
    fun reset() {
        frames = 0
        windowMinLag = Long.MAX_VALUE
        settledLag = null
    }

    private companion object {
        const val NANOS_PER_SECOND = 1_000_000_000L
        const val NANOS_PER_MILLI = 1_000_000L
    }
}
