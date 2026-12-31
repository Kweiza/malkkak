package app.malgyeol.core.importer

import app.malgyeol.core.audio.PcmFormat
import app.malgyeol.core.importer.decode.DeclaredLength
import app.malgyeol.core.importer.decode.DecodeEnd
import app.malgyeol.core.importer.decode.DecodedWav
import app.malgyeol.core.importer.decode.PcmEncoding
import app.malgyeol.core.importer.decode.PcmLayout
import com.google.common.truth.Truth.assertThat
import java.time.Instant
import org.junit.Test

class ImportRulesTest {
    private val now = Instant.parse("2026-12-29T00:00:00Z").toEpochMilli()

    @Test
    fun `제목은 확장자만 뺀 파일 이름이다`() {
        assertThat(titleOf("음성 250101_093000.m4a")).isEqualTo("음성 250101_093000")
        assertThat(titleOf("통화.녹음.3GA")).isEqualTo("통화.녹음")
        assertThat(titleOf("회의 2026.12.29")).isEqualTo("회의 2026.12.29")
        assertThat(titleOf("이름만")).isEqualTo("이름만")
        assertThat(titleOf(".mp3")).isEmpty()
        assertThat(extensionOf("a.MP3")).isEqualTo("mp3")
        assertThat(extensionOf("../../x.한글")).isNull()
    }

    @Test
    fun `파일에 적힌 때를 읽되 시계가 틀린 기기의 것은 버린다`() {
        assertThat(mediaDate("20261228T060405.000Z", now)).isEqualTo(Instant.parse("2026-12-28T06:04:05Z").toEpochMilli())
        for (wrong in listOf(null, "", "2024", "19040101T000000.000Z", "19700101T000000.000Z", "20301231T000000.000Z", "20261345T000000.000Z")) {
            assertThat(mediaDate(wrong, now)).isNull()
        }
    }

    @Test
    fun `압축한 녹음은 그대로 두고 무손실과 큰 파일은 두지 않는다`() {
        val hour = 48_000L * 2 * 3600
        fun kbps(rate: Long) = rate * 1000 / 8 * 3600
        for (rate in listOf(32L, 128L, 256L, 320L)) assertThat(isWorthKeeping(kbps(rate), hour)).isTrue()
        for (rate in listOf(768L, 900L, 5_000L)) assertThat(isWorthKeeping(kbps(rate), hour)).isFalse()
    }

    @Test
    fun `적힌 길이보다 짧으면 그렇다고 말하고 어림한 길이로는 말하지 않는다`() {
        fun shortfall(actual: Long, declared: Long?, isEstimated: Boolean = false, end: DecodeEnd = DecodeEnd.COMPLETE) = shortfallOf(
            DecodedWav(
                PcmFormat(1_000), actual, declared?.let { DeclaredLength(it * 1000, isEstimated) },
                PcmLayout(1_000, 1, 0, PcmEncoding.S16),
            ),
            end,
        )
        assertThat(shortfall(60_000, 60_040)).isNull()
        assertThat(shortfall(3_590_000, 3_600_000)).isNull()
        assertThat(shortfall(10_780_000, 10_800_000)).isEqualTo(Shortfall.Shorter(10_800_000))
        assertThat(shortfall(90_000, 60_000)).isNull()
        assertThat(shortfall(60_000, null)).isNull()
        assertThat(shortfall(60_000, 90_000, isEstimated = true)).isNull()
        assertThat(shortfall(60_000, 90_000)).isEqualTo(Shortfall.Shorter(90_000))
        assertThat(shortfall(60_000, null, end = DecodeEnd.BROKEN)).isEqualTo(Shortfall.Broken)
    }
}
