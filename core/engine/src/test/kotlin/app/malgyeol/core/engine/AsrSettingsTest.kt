package app.malgyeol.core.engine

import app.malgyeol.core.engine.host.asrSettings
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** 이 글이 같아야 멈춘 전사를 잇는다. */
class AsrSettingsTest {
    @Test
    fun `단어가 없으면 이 기능이 없던 때와 같다`() {
        assertThat(asrSettings("ko", isCleanStyle = false, wordsFingerprint = null)).isEqualTo("language=ko,style=verbatim")
        assertThat(asrSettings("auto", isCleanStyle = true, wordsFingerprint = null)).isEqualTo("language=auto,style=clean")
    }

    @Test
    fun `단어장이 바뀌면 달라진다`() {
        val before = asrSettings("ko", isCleanStyle = false, wordsFingerprint = "a1")
        assertThat(before).isEqualTo("language=ko,style=verbatim,words=a1")
        assertThat(asrSettings("ko", isCleanStyle = false, wordsFingerprint = "b2")).isNotEqualTo(before)
    }
}
