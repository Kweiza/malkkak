package app.malgyeol.feature.transcript.playback

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RepeatRangeTest {
    @Test
    fun `단추를 누를 때마다 시작, 끝, 그만두기로 넘어간다`() {
        val started = null.next(1_000)
        assertThat(started).isEqualTo(RepeatRange(1_000))
        assertThat(started.next(1_200)).isEqualTo(RepeatRange(1_200)) // 너무 짧다
        assertThat(started.next(300)).isEqualTo(RepeatRange(300)) // 앞으로 돌아갔다
        val whole = started.next(4_000)
        assertThat(whole).isEqualTo(RepeatRange(1_000, 4_000))
        assertThat(whole.next(2_000)).isNull()
    }

    @Test
    fun `끝을 정하기 전에는 어디로 가도 구간 안이다`() {
        assertThat(0L in RepeatRange(1_000)).isTrue()
        assertThat(4_000L in RepeatRange(1_000, 4_000)).isFalse()
        assertThat(1_000L in RepeatRange(1_000, 4_000)).isTrue()
    }
}
