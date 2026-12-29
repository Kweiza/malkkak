package app.malgyeol.core.audio.capture

import app.malgyeol.core.audio.PcmFormat
import app.malgyeol.core.audio.sinePcm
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

    private fun feed(detector: DropDetector, seconds: Int, startNanos: Long, clockSkew: Double = 1.0): Pair<Long, List<Long>> {
        var now = startNanos
        val found = mutableListOf<Long>()
        repeat(seconds * 50) {
            now += (20_000_000 * clockSkew).toLong()
            detector.onFrames(now, 960).takeIf { lost -> lost > 0 }?.let(found::add)
        }
        return now to found
    }

    @Test
    fun `시간대로 들어오면 유실이 없다`() {
        assertThat(feed(DropDetector(format), 60, 0).second).isEmpty()
    }

    @Test
    fun `기기 시계가 조금 어긋나도 유실로 보지 않는다`() {
        assertThat(feed(DropDetector(format), 4 * 3_600, 0, clockSkew = 1.0002).second).isEmpty()
    }

    @Test
    fun `잠깐 밀렸다가 한꺼번에 들어오면 유실이 아니다`() {
        val detector = DropDetector(format)
        val (now, _) = feed(detector, 12, 0)
        val late = now + 1_000_000_000
        val burst = (1..50).map { detector.onFrames(late, 960) }
        assertThat(burst.sum() + feed(detector, 20, late).second.sum()).isEqualTo(0)
    }

    @Test
    fun `돌아오지 않는 공백은 길이까지 찾는다`() {
        val detector = DropDetector(format)
        val (now, _) = feed(detector, 12, 0)
        val lost = feed(detector, 20, now + 700_000_000).second
        assertThat(lost).containsExactly(700L)
    }
}
