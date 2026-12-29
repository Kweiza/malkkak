package app.malgyeol.core.database

import com.google.common.truth.Truth.assertThat
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import org.junit.Test

class TrashTimeTest {
    private val network = 1_800_000_000_000L

    private fun reading(boot: Int, elapsed: Duration, network: Long? = null) = ClockReading(boot, elapsed.inWholeMilliseconds, network)

    private fun passed(vararg readings: ClockReading): Duration =
        with(readings.drop(1).fold(TrashTime(0, readings[0]), TrashTime::at)) { millis }.let { Duration.parse("${it}ms") }

    @Test
    fun `껐다 켜지 않았으면 켠 뒤로 흐른 만큼 센다`() {
        assertThat(passed(reading(1, 5.hours), reading(1, 9.hours), reading(1, 10.days))).isEqualTo(10.days - 5.hours)
    }

    @Test
    fun `껐다 켜지 않았으면 망의 시각이 튀어도 보지 않는다`() {
        assertThat(passed(reading(1, 5.hours, network), reading(1, 6.hours, network + 400.days.inWholeMilliseconds))).isEqualTo(1.hours)
        assertThat(passed(reading(1, 5.hours, network), reading(1, 6.hours, network - 400.days.inWholeMilliseconds))).isEqualTo(1.hours)
    }

    @Test
    fun `먼저 읽은 것이 나중에 와도 두 번 세지 않는다`() {
        assertThat(passed(reading(1, 5.hours), reading(1, 7.hours), reading(1, 6.hours), reading(1, 8.hours))).isEqualTo(3.hours)
    }

    @Test
    fun `껐다 켠 동안은 망의 시각으로 센다`() {
        val later = network + 12.days.inWholeMilliseconds
        assertThat(passed(reading(1, 5.hours, network), reading(2, 1.minutes, later))).isEqualTo(12.days)
        // 켠 뒤로 이만큼은 분명히 흘렀다.
        assertThat(passed(reading(1, 5.hours, network), reading(2, 3.days, network + 1))).isEqualTo(3.days)
    }

    @Test
    fun `망의 시각을 모르면 켠 뒤로 흐른 만큼만 세어 늦을지언정 이르지 않다`() {
        assertThat(passed(reading(1, 5.hours), reading(2, 2.hours))).isEqualTo(2.hours)
        assertThat(passed(reading(1, 5.hours, network), reading(2, 2.hours))).isEqualTo(2.hours)
        assertThat(passed(reading(1, 5.hours), reading(2, 2.hours, network))).isEqualTo(2.hours)
    }

    @Test
    fun `껐다 켜지 않았으면 망의 시각을 잠깐 몰라도 다음에 껐다 켤 때 견준다`() {
        val later = network + 20.days.inWholeMilliseconds
        assertThat(passed(reading(1, 5.hours, network), reading(1, 5.days), reading(2, 1.hours, later))).isEqualTo(20.days)
    }

    @Test
    fun `망 없이 켠 동안 넣은 것을 꺼져 있던 동안만큼 일찍 지우지 않는다`() {
        val before = TrashTime(0, reading(1, 5.hours, network))
        // 스무 날 꺼 두었다가 망 없이 켜고 한 시간 뒤에 넣었다. 다시 켜고서야 망의 시각을 알았다.
        val put = before.at(reading(2, 1.hours))
        val later = put.at(reading(3, 2.hours, network + 20.days.inWholeMilliseconds + 4.hours.inWholeMilliseconds))
        assertThat(later.millis - put.millis).isEqualTo(2.hours.inWholeMilliseconds)
    }

    @Test
    fun `남은 날은 넣은 때부터 서른 날이고 마지막 날까지 하루로 보인다`() {
        fun left(after: Duration) = daysLeft(trashedAt = 7, now = 7 + after.inWholeMilliseconds)
        assertThat(left(Duration.ZERO)).isEqualTo(30)
        assertThat(left(23.hours)).isEqualTo(30)
        assertThat(left(1.days)).isEqualTo(29)
        assertThat(left(29.days)).isEqualTo(1)
        assertThat(left(30.days)).isEqualTo(1)
        assertThat(left(90.days)).isEqualTo(1)
    }
}
