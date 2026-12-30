package app.malgyeol.core.audio.capture

import app.malgyeol.core.audio.PcmFormat
import app.malgyeol.core.audio.sinePcm
import com.google.common.collect.Range
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CaptureRulesTest {
    private val format = PcmFormat(48_000)

    @Test
    fun `표본율은 48kHz 를 먼저 고른다`() {
        assertThat(chooseSampleRate(intArrayOf())).isEqualTo(48_000)
        assertThat(chooseSampleRate(intArrayOf(8_000, 48_000, 96_000))).isEqualTo(48_000)
        assertThat(chooseSampleRate(intArrayOf(8_000, 16_000))).isEqualTo(16_000)
        assertThat(chooseSampleRate(intArrayOf(96_000, 192_000))).isEqualTo(96_000)
    }

    @Test
    fun `소리 크기는 dBFS 로 잰다`() {
        val meter = LevelMeter()
        val pcm = sinePcm(format, 48_000, amplitude = 0.5)
        meter.add(pcm, 0, pcm.size)
        val level = meter.take()
        assertThat(level.peakDb).isWithin(0.1f).of(-6.02f)
        assertThat(level.rmsDb).isWithin(0.1f).of(-9.03f)
        assertThat(level.isClipping).isFalse()
        assertThat(meter.take()).isEqualTo(SoundLevel.SILENCE)
    }

    @Test
    fun `가장 큰 음수 표본도 넘치지 않는다`() {
        val meter = LevelMeter()
        meter.add(byteArrayOf(0x00, 0x80.toByte()), 0, 2)
        val level = meter.take()
        assertThat(level.peakDb).isEqualTo(0f)
        assertThat(level.isClipping).isTrue()
    }

    @Test
    fun `남은 녹음 시간은 비상 여유를 뺀 값이다`() {
        val policy = StoragePolicy(format)
        val oneHour = format.bytesPerSecond * 3_600L
        assertThat(policy.remainingMillis(StoragePolicy.RESERVE_BYTES + oneHour)).isEqualTo(3_600_000)
        assertThat(policy.mustStop(StoragePolicy.RESERVE_BYTES)).isTrue()
        assertThat(policy.isLow(policy.lowBytes - format.bytesPerSecond)).isTrue()
        assertThat(policy.isLow(policy.lowBytes)).isFalse()
        assertThat(policy.canStart(StoragePolicy.RESERVE_BYTES + format.bytesPerSecond * 59L)).isFalse()
        assertThat(policy.canStart(StoragePolicy.RESERVE_BYTES + format.bytesPerSecond * 60L)).isTrue()
    }

    @Test
    fun `전부 0인 입력이 3초 이어지면 죽은 마이크로 본다`() {
        val waveform = LiveWaveform(format)
        val zeros = ByteArray(format.bytesPerSecond / 50)
        repeat(149) { waveform.add(zeros, zeros.size) {} }
        assertThat(waveform.isInputDead).isFalse()
        repeat(2) { waveform.add(zeros, zeros.size) {} }
        assertThat(waveform.isInputDead).isTrue()

        val quiet = sinePcm(format, 48_000, amplitude = 0.001)
        waveform.add(quiet, quiet.size) {}
        assertThat(waveform.isInputDead).isFalse()
    }

    // ---- 유실 감지 ----

    /** 20ms 블록을 [seconds] 초만큼 넣는다. 끝난 시각과, 잃은 길이와 그것이 드러날 때까지 받은 초를 돌려준다. */
    private fun feed(detector: DropDetector, seconds: Int, startNanos: Long, clockSkew: Double = 1.0): Pair<Long, List<Drop>> {
        var now = startNanos
        val found = mutableListOf<Drop>()
        repeat(seconds * 50) {
            now += (20_000_000 * clockSkew).toLong()
            detector.onFrames(now, 960)?.let(found::add)
        }
        return now to found
    }

    private fun Long.plusMillis(millis: Long) = this + millis * 1_000_000

    @Test
    fun `시간대로 들어오면 유실이 없다`() {
        val detector = DropDetector(format)
        assertThat(feed(detector, 60, 0).second).isEmpty()
        assertThat(detector.end()).isNull()
    }

    @Test
    fun `기기 시계가 조금 어긋나도 유실로 보지 않는다`() {
        for (skew in listOf(1.0002, 0.9998, 1.001)) {
            val detector = DropDetector(format)
            assertThat(feed(detector, 4 * 3_600, 0, skew).second).isEmpty()
            assertThat(detector.end()).isNull()
        }
    }

    @Test
    fun `잠깐 밀렸다가 한꺼번에 들어오면 유실이 아니다`() {
        val detector = DropDetector(format)
        val (now, _) = feed(detector, 12, 0)
        val late = now.plusMillis(1_000)
        assertThat((1..50).mapNotNull { detector.onFrames(late, 960) }).isEmpty()
        assertThat(feed(detector, 20, late).second).isEmpty()
        assertThat(detector.end()).isNull()
    }

    @Test
    fun `몇 초 동안 밀린 채로 오다가 돌아와도 유실이 아니다`() {
        val detector = DropDetector(format)
        val (now, _) = feed(detector, 5, 0)
        val (end, found) = feed(detector, 7, now.plusMillis(210))
        assertThat(found).isEmpty()
        assertThat((1..11).mapNotNull { detector.onFrames(end, 960) }).isEmpty()
        assertThat(feed(detector, 20, end).second).isEmpty()
        assertThat(detector.end()).isNull()
    }

    @Test
    fun `돌아오지 않는 공백은 길이와 자리를 찾는다`() {
        val detector = DropDetector(format)
        val (now, _) = feed(detector, 12, 0)
        val lost = feed(detector, 20, now.plusMillis(700)).second.single()
        assertThat(lost.lostMillis).isEqualTo(700)
        // 10초를 기다려 본 뒤에 알지만, 자리는 잃은 곳을 가리킨다.
        assertThat(format.framesToMillis(lost.framesAgo)).isIn(Range.closed(10_000L, 10_040L))
    }

    @Test
    fun `끝나기 직전에 잃은 것도, 시작하자마자 잃은 것도 센다`() {
        val late = DropDetector(format)
        val (now, _) = feed(late, 12, 0)
        assertThat(feed(late, 1, now.plusMillis(700)).second).isEmpty()
        val atEnd = checkNotNull(late.end())
        assertThat(atEnd.lostMillis).isEqualTo(700)
        assertThat(format.framesToMillis(atEnd.framesAgo)).isEqualTo(1_000)

        // 끝나기 전 10초 안에 두 번 잃으면 합쳐서 하나로 적는다.
        val twice = DropDetector(format)
        val (once, _) = feed(twice, 12, 0)
        val (again, _) = feed(twice, 3, once.plusMillis(300))
        feed(twice, 1, again.plusMillis(400))
        assertThat(twice.end()?.lostMillis).isEqualTo(700)

        val short = DropDetector(format)
        val (first, _) = feed(short, 1, 0)
        feed(short, 2, first.plusMillis(400))
        assertThat(short.end()?.lostMillis).isEqualTo(400)
    }

    @Test
    fun `조금씩 자꾸 새는 것도 모아서 센다`() {
        val detector = DropDetector(format)
        var now = 0L
        var counted = 0L
        repeat(60) {
            val (end, found) = feed(detector, 2, now)
            counted += found.sumOf { it.lostMillis }
            now = end.plusMillis(60) // 한 번에 잃는 것은 문턱보다 작다
        }
        counted += detector.end()?.lostMillis ?: 0
        assertThat(counted).isIn(Range.closed(3_100L, 3_540L)) // 실제로 잃은 것은 59번, 3,540ms
    }
}
