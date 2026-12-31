package app.malgyeol.feature.update

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

class AppVersionTest {
    private fun tag(text: String) = checkNotNull(AppVersion.ofTag(text)) { text }

    @Test
    fun `글자가 아니라 숫자로 견준다`() {
        val inOrder = listOf("v0.9.9", "v1.0.0", "v1.0.10", "v1.1.0", "v1.9.9", "v1.10.0", "v2.0.0", "v10.0.0").map(::tag)
        assertThat(inOrder).isInStrictOrder()
        assertThat(tag("v1.10.0")).isGreaterThan(tag("v1.9.9"))
        assertThat(tag("v1.2.0")).isEqualTo(tag("1.2.0"))
        assertThat(tag("v1.2.0").toString()).isEqualTo("1.2.0")
    }

    @Test
    fun `시험용 앱의 꼬리는 버전이 아니다`() {
        assertThat(AppVersion.ofInstalled("1.1.0-debug")).isEqualTo(tag("v1.1.0"))
        assertThat(AppVersion.ofInstalled("1.1.0")).isEqualTo(tag("v1.1.0"))
        assertThat(AppVersion.ofInstalled("모름")).isNull()
    }

    @Test
    fun `처음 보는 꼴의 이름은 읽지 않는다`() {
        val strange = listOf(
            "", "v", "latest", "v1", "v1.2", "v1.2.0.1", "v1.2.0-rc1", "v1.2.0 ", "V1.2.0", "vv1.2.0", "v-1.2.0", "v1.2.x", "v1..0",
            "release-1.2.0", "v1.2.0\n", "v99999999999.0.0", "v١.٢.٠", "nightly-2026-12-31",
        )
        for (name in strange) assertWithMessage("「$name」").that(AppVersion.ofTag(name)).isNull()
    }
}
