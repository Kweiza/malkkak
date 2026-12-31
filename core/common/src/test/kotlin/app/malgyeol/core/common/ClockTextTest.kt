package app.malgyeol.core.common

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ClockTextTest {
    @Test
    fun `한 시간을 넘을 때만 시간 자리를 붙인다`() {
        assertThat(clockText(0)).isEqualTo("00:00")
        assertThat(clockText(59_999)).isEqualTo("00:59")
        assertThat(clockText(3_599_000)).isEqualTo("59:59")
        assertThat(clockText(3_723_000)).isEqualTo("1:02:03")
        assertThat(clockText(36_000_000)).isEqualTo("10:00:00")
    }

    @Test
    fun `음수는 0으로 본다`() {
        assertThat(clockText(-5)).isEqualTo("00:00")
    }
}
