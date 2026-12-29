package app.malgyeol.core.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ColorContrastTest {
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

    @Test
    fun `바탕마다 그 위에 오는 글자가 4점5 대 1 을 넘긴다`() {
        for (scheme in listOf(LightColors, DarkColors)) {
            for (ground in listOf(scheme.surface, scheme.panel, scheme.surfaceContainerHigh, scheme.floating)) {
                for (text in listOf(scheme.onSurface, scheme.onSurfaceVariant, scheme.tertiary, scheme.error)) {
                    assertThat(contrast(text, ground)).isAtLeast(4.5f)
                }
            }
            assertThat(contrast(scheme.onSurfaceVariant, scheme.surfaceContainerHighest)).isAtLeast(4.5f)
            assertThat(contrast(scheme.onPrimary, scheme.primary)).isAtLeast(4.5f)
            assertThat(contrast(scheme.onRecord, scheme.record)).isAtLeast(4.5f)
            assertThat(contrast(scheme.onSurface, scheme.chosen)).isAtLeast(4.5f)
            assertThat(contrast(scheme.onErrorContainer, scheme.errorContainer)).isAtLeast(4.5f)
        }
    }

    @Test
    fun `단추와 스위치의 꼴은 바탕과 3 대 1 을 넘긴다`() {
        for (scheme in listOf(LightColors, DarkColors)) {
            for (ground in listOf(scheme.surface, scheme.panel)) {
                assertThat(contrast(scheme.outline, ground)).isAtLeast(3f)
            }
            for (ground in listOf(scheme.surface, scheme.panel, scheme.floating)) {
                assertThat(contrast(scheme.record, ground)).isAtLeast(3f)
            }
        }
    }
}
