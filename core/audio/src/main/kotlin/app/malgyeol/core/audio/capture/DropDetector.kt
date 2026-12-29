package app.malgyeol.core.audio.capture

import app.malgyeol.core.audio.PcmFormat

/** 잃은 소리 하나. [framesAgo] 는 잃은 자리 뒤로 지금까지 받은 프레임 수다. */
internal class Drop(val lostMillis: Long, val framesAgo: Long)

/**
 * 받은 표본 수가 흐른 시간보다 모자라는지 본다.
 *
 * AudioRecord 는 안쪽 버퍼가 넘쳐도 알려 주지 않는다. 그래서 시계와 표본 수의 차이를 재고, 그 차이가 벌어진 채
 * [patienceNanos] 동안 돌아오지 않으면 그만큼 잃었다고 본다. 밀렸다 한꺼번에 들어오는 것은 그 안에 돌아온다. 바쁜 에뮬레이터에서
 * 0.2초 밀린 채로 5초 넘게 오다가 돌아온 적이 있다.
 */
internal class DropDetector(
    private val format: PcmFormat,
    private val patienceNanos: Long = 10_000_000_000,
    private val thresholdMillis: Long = 150,
) {
    private var startedAt = 0L
    private var lastAt = 0L
    private var frames = 0L

    /** 잃은 것이 없을 때의 차이. 이미 알린 것은 여기에 들어 있다. */
    private var baseline = 0L
    private var baselineMovesAt = 0L
    private var smallestLag = Long.MAX_VALUE

    /** 차이가 벌어지기 전의 마지막 자리. */
    private var goodFrames = 0L

    /** 차이가 벌어진 때와 그 뒤로 가장 작은 차이. 벌어지지 않았으면 null. */
    private var late: Late? = null

    private class Late(val since: Long, var smallestLag: Long)

    /** 새로 잃은 것이 드러나면 그것, 아니면 null. */
    fun onFrames(nowNanos: Long, count: Int): Drop? {
        if (frames == 0L) {
            startedAt = nowNanos - count * NANOS_PER_SECOND / format.sampleRateHz
            baselineMovesAt = nowNanos + CLOCK_WINDOW_NANOS
        }
        frames += count
        lastAt = nowNanos
        val lag = lagAt(nowNanos)
        if (lag < baseline + thresholdMillis) {
            moveBaseline(nowNanos, lag)
            goodFrames = frames
            late = null
            return null
        }
        val current = late ?: Late(nowNanos, lag).also { late = it }
        current.smallestLag = minOf(current.smallestLag, lag)
        return if (nowNanos - current.since < patienceNanos) null else settle(current.smallestLag)
    }

    /**
     * [nowNanos] 에서 끊는다. 아직 돌아오지 않은 것은 이제 돌아올 수 없으니 잃은 것이다. 마지막 표본 뒤로 아무것도 오지 않은
     * 시간도 들어간다. 다음에 받는 표본부터 새로 센다.
     */
    fun end(nowNanos: Long = lastAt): Drop? {
        if (frames == 0L) return null
        val lag = lagAt(maxOf(nowNanos, lastAt))
        val drop = if (lag < baseline + thresholdMillis) null else settle(lag)
        frames = 0
        goodFrames = 0
        late = null
        baseline = 0
        smallestLag = Long.MAX_VALUE
        return drop
    }

    private fun lagAt(nowNanos: Long) = (nowNanos - startedAt) / NANOS_PER_MILLI - format.framesToMillis(frames)

    private fun settle(lag: Long): Drop {
        val drop = Drop(lag - baseline, frames - goodFrames)
        baseline = lag
        smallestLag = Long.MAX_VALUE
        goodFrames = frames
        late = null
        return drop
    }

    /** 기기의 두 시계가 천천히 어긋나는 것은 따라간다. 그보다 빨리 벌어지는 것은 따라가지 않아, 조금씩 새는 것도 쌓이면 드러난다. */
    private fun moveBaseline(nowNanos: Long, lag: Long) {
        baseline = minOf(baseline, lag)
        smallestLag = minOf(smallestLag, lag)
        if (nowNanos < baselineMovesAt) return
        baseline = minOf(baseline + CLOCK_DRIFT_MILLIS, smallestLag)
        smallestLag = Long.MAX_VALUE
        baselineMovesAt = nowNanos + CLOCK_WINDOW_NANOS
    }

    private companion object {
        const val NANOS_PER_SECOND = 1_000_000_000L
        const val NANOS_PER_MILLI = 1_000_000L

        const val CLOCK_WINDOW_NANOS = 5_000_000_000L

        /** [CLOCK_WINDOW_NANOS] 마다 이만큼까지는 시계 탓으로 본다. 5초에 10ms 면 0.2% 로, USB 마이크에 허락된 어긋남(0.05%)보다 넉넉하다. */
        const val CLOCK_DRIFT_MILLIS = 10L
    }
}
