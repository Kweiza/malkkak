package app.malgyeol.core.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SpeakerColorsTest {
    private fun contrast(a: Color, b: Color): Float {
        val (dark, light) = listOf(a.luminance(), b.luminance()).sorted()
        return (light + 0.05f) / (dark + 0.05f)
    }

    @Test
    fun `화자 이름은 두 모드 모두 바탕과 4점5 대 1 을 넘긴다`() {
        for (scheme in listOf(LightColors, DarkColors)) {
            val colors = (1..8).map(scheme::speaker)
            assertThat(colors.toSet()).hasSize(8)
            for (color in colors) assertThat(contrast(color, scheme.panel)).isAtLeast(4.5f)
            assertThat(scheme.speaker(9)).isEqualTo(colors[0])
        }
    }

    @Test
    fun `재생 자리의 바탕 위에서도 글자가 읽힌다`() {
        for (scheme in listOf(LightColors, DarkColors)) {
            for (text in listOf(scheme.onSurface, scheme.onSurfaceVariant)) {
                assertThat(contrast(text, scheme.tertiaryContainer)).isAtLeast(4.5f)
                assertThat(contrast(text, scheme.surfaceVariant)).isAtLeast(4.5f)
            }
        }
    }
}
