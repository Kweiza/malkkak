package app.malgyeol.core.audio.resample

import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 표본율을 바꾼다. 소리를 조금씩 넣으면 조금씩 나온다. 조각의 크기는 결과에 영향이 없다.
 *
 * Kaiser 창을 씌운 sinc 를 유리수 비율로 나눠 쓴다(48000 → 16000 은 3분의 1, 44100 → 16000 은 441분의 160).
 * 나이퀴스트의 91.3 % 까지 그대로 두고 그 위를 100 dB 낮춘다. 16비트 녹음의 잡음 바닥(-98 dB)보다 아래다.
 *
 * 필터가 만드는 지연은 빼고 낸다. 출력 n 번 표본은 정확히 입력의 `n / outputRate` 초이므로 전사 시각이
 * 원본 녹음의 시간축과 어긋나지 않는다. 처음과 끝의 바깥은 무음으로 본다.
 */
class Resampler(inputRate: Int, outputRate: Int) {
    init {
        require(inputRate > 0 && outputRate > 0) { "표본율은 양수여야 한다: $inputRate, $outputRate" }
    }

    private val up: Int
    private val down: Int

    init {
        val divisor = gcd(inputRate, outputRate)
        up = outputRate / divisor
        down = inputRate / divisor
    }

    private val filter = PolyphaseFilter.design(inputRate, outputRate, phases = up)

    /** 창 안의 입력. 앞에는 필터 반쪽만큼 무음을 둔다. */
    private var window = FloatArray(filter.taps * 2)
    private var filled = filter.taps / 2 - 1

    /** 다음 출력이 쓸 첫 탭의 자리와 위상. */
    private var at = 0
    private var phase = 0

    private var consumed = 0L
    private var produced = 0L
    private var output = FloatArray(0)

    /** 입력 [frames] 개에서 나오는 출력의 개수. */
    fun outputFrames(frames: Long): Long = (frames * up + down - 1) / down

    /**
     * 입력이 [frames] 개까지 왔을 때 이미 정해진 출력의 개수. [finish] 없이 [process] 만으로 나오는 것이고, 뒤에 무엇이 이어지든 그대로다.
     *
     * 출력 하나는 그 뒤의 입력을 필터 반쪽만큼 본다.
     */
    fun settledFrames(frames: Long): Long = outputFrames((frames - filter.taps / 2).coerceAtLeast(0))

    /**
     * 출력 [output] 번부터 처음부터 한 것과 비트까지 같게 내려면 새로 만든 것에 입력을 어디서부터 넣어야 하는가.
     *
     * 위상이 0 인 자리에서 시작하고, 필터가 앞의 무음을 보지 않을 만큼 앞서 넣는다.
     */
    fun startFor(output: Long): Start {
        val firstNeeded = output * down / up - (filter.taps / 2 - 1)
        val rounds = firstNeeded.coerceAtLeast(0) / down
        return Start(inputFrame = rounds * down, skippedOutputs = output - rounds * up)
    }

    /** @property skippedOutputs 앞에서 버릴 출력의 개수. */
    data class Start(val inputFrame: Long, val skippedOutputs: Long)

    /** [input] 앞의 [count] 개를 넣고, 나온 것을 [sink] 에 준다. 배열은 다음 호출 때 다시 쓴다. */
    fun process(input: FloatArray, count: Int, sink: (samples: FloatArray, count: Int) -> Unit) {
        append(input, count)
        consumed += count
        drain(limit = Long.MAX_VALUE, sink)
    }

    /** 입력이 끝났다. 필터에 남은 것까지 내보낸다. */
    fun finish(sink: (samples: FloatArray, count: Int) -> Unit) {
        append(FloatArray(filter.taps), filter.taps)
        drain(limit = outputFrames(consumed), sink)
    }

    private fun append(input: FloatArray, count: Int) {
        // 다 쓴 앞부분을 버린다.
        window.copyInto(window, 0, at, filled)
        filled -= at
        at = 0
        if (filled + count > window.size) window = window.copyOf(maxOf(window.size * 2, filled + count))
        input.copyInto(window, filled, 0, count)
        filled += count
    }

    private fun drain(limit: Long, sink: (FloatArray, Int) -> Unit) {
        val ready = ((filled - at).toLong() * up / down + 1).toInt()
        if (output.size < ready) output = FloatArray(ready)
        var count = 0
        while (at + filter.taps <= filled && produced < limit) {
            output[count++] = filter.apply(window, at, phase)
            produced++
            phase += down
            at += phase / up
            phase %= up
        }
        if (count > 0) sink(output, count)
    }
}

/** 위상마다 탭 [taps] 개. 위상 p 는 입력 표본 사이의 `p / phases` 자리에서 읽는다. */
internal class PolyphaseFilter private constructor(val taps: Int, private val coefficients: FloatArray) {
    fun apply(window: FloatArray, at: Int, phase: Int): Float {
        val base = phase * taps
        // 넷으로 나눠 더하면 앞 덧셈을 기다리지 않아 몇 배 빠르다. taps 는 4 의 배수다.
        var a = 0f
        var b = 0f
        var c = 0f
        var d = 0f
        var i = 0
        while (i < taps) {
            a += window[at + i] * coefficients[base + i]
            b += window[at + i + 1] * coefficients[base + i + 1]
            c += window[at + i + 2] * coefficients[base + i + 2]
            d += window[at + i + 3] * coefficients[base + i + 3]
            i += 4
        }
        return (a + b) + (c + d)
    }

    companion object {
        /** 저지대역을 이만큼 낮춘다. */
        private const val ATTENUATION_DB = 100.0

        /** 이 비율까지 그대로 둔다. 나이퀴스트에서 저지대역이 시작한다. soxr 의 HQ 와 같은 값이다. */
        private const val PASSBAND = 0.913

        fun design(inputRate: Int, outputRate: Int, phases: Int): PolyphaseFilter {
            val nyquist = minOf(inputRate, outputRate) / 2.0
            val transition = nyquist * (1 - PASSBAND) / inputRate
            val cutoff = nyquist * (1 + PASSBAND) / 2 / inputRate
            // Kaiser 의 식: 탭 수와 창의 모양은 낮추고 싶은 양과 넘어가는 폭으로 정해진다.
            val needed = (ATTENUATION_DB - 7.95) / (2.285 * 2 * PI * transition) + 1
            val taps = ceil(needed / 4).toInt() * 4
            val beta = 0.1102 * (ATTENUATION_DB - 8.7)
            val half = taps / 2

            val coefficients = FloatArray(taps * phases)
            for (phase in 0 until phases) {
                val row = DoubleArray(taps) { i ->
                    val t = i - (half - 1) - phase.toDouble() / phases
                    2 * cutoff * sinc(2 * cutoff * t) * kaiser(t / half, beta)
                }
                // 위상마다 합을 1 로 맞춘다. 그래야 일정한 소리에 위상을 따라 도는 잔물결이 생기지 않는다.
                val sum = row.sum()
                for (i in 0 until taps) coefficients[phase * taps + i] = (row[i] / sum).toFloat()
            }
            return PolyphaseFilter(taps, coefficients)
        }

        private fun sinc(x: Double): Double = if (x == 0.0) 1.0 else sin(PI * x) / (PI * x)

        private fun kaiser(x: Double, beta: Double): Double =
            if (x <= -1 || x >= 1) 0.0 else besselI0(beta * sqrt(1 - x * x)) / besselI0(beta)

        /** 0차 변형 베셀 함수. 더해지는 값이 무시할 만큼 작아질 때까지 급수를 더한다. */
        private fun besselI0(x: Double): Double {
            var sum = 1.0
            var term = 1.0
            var k = 1
            while (term > sum * 1e-17) {
                term *= (x / (2 * k)) * (x / (2 * k))
                sum += term
                k++
            }
            return sum
        }
    }
}

private tailrec fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)
