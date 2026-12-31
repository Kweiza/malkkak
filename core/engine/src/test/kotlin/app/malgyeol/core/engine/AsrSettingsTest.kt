package app.malgyeol.core.engine

import app.malgyeol.core.engine.host.asrSettings
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** 이 글이 같아야 멈춘 전사를 잇는다. */
class AsrSettingsTest {
    private fun settings(
        language: String = "ko",
        isCleanStyle: Boolean = false,
        rehearsMissed: Boolean = false,
        wordsFingerprint: String? = null,
    ) = asrSettings(language, isCleanStyle, rehearsMissed, wordsFingerprint)

    @Test
    fun `단어도 없고 다시 듣지도 않으면 그 기능들이 없던 때와 같다`() {
        assertThat(settings()).isEqualTo("language=ko,style=verbatim")
        assertThat(settings("auto", isCleanStyle = true)).isEqualTo("language=auto,style=clean")
    }

    @Test
    fun `단어장이 바뀌면 달라진다`() {
        val before = settings(wordsFingerprint = "a1")
        assertThat(before).isEqualTo("language=ko,style=verbatim,words=a1")
        assertThat(settings(wordsFingerprint = "b2")).isNotEqualTo(before)
    }

    @Test
    fun `빠진 말을 다시 듣는지가 바뀌면 달라진다`() {
        assertThat(settings(rehearsMissed = true)).isNotEqualTo(settings())
        assertThat(settings(rehearsMissed = true, wordsFingerprint = "a1")).isNotEqualTo(settings(wordsFingerprint = "a1"))
    }
}
