package app.malgyeol.feature.export

import app.malgyeol.core.export.ExportDocument
import app.malgyeol.core.export.ExportFormat
import app.malgyeol.core.export.ExportMark
import app.malgyeol.core.export.ExportSpeaker
import app.malgyeol.core.export.ExportTime
import app.malgyeol.core.export.ExportSpan
import app.malgyeol.core.export.ExportUtterance
import app.malgyeol.core.export.TextVersion
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.time.OffsetDateTime
import org.junit.Test

class ExportStateTest {
    private val audio = AudioToExport(File("audio.wav"), bytes = 1, isImported = false)
    private val said = ExportUtterance(0, 400, ExportSpeaker.NotSeparated, listOf(ExportSpan("네", ExportTime(0, 400))))
    private val memo = ExportMark(1_000, "혼자 볼 것")
    private val text = ExportChoice.Text(ExportFormat.TXT)

    private fun state(
        hasText: Boolean, hasMarks: Boolean, hasSound: Boolean = true, picks: ExportPicks = ExportPicks(choice = text), hasEditedText: Boolean = hasText,
    ): ExportState {
        val document = ExportDocument(
            "회의", OffsetDateTime.parse("2026-12-29T15:04:05+09:00"), 60_000, TextVersion.ORIGINAL,
            listOf(said).filter { hasText }, listOf(memo).filter { hasMarks },
        )
        val versions = ExportVersions(document, document.copy(version = TextVersion.EDITED, utterances = listOf(said).filter { hasEditedText }))
        return ExportState(ExportSource("회의", hasSound, audio.takeIf { hasSound }, versions), picks)
    }

    private fun ExportState.offered() = choices.filter(::offers).map { if (it is ExportChoice.Text) it.format.extension else "소리" }

    @Test
    fun `글이 있으면 북마크와 메모는 고를 때만 넣는다`() {
        val opened = state(hasText = true, hasMarks = true)
        assertThat(opened.options.includeMarks).isFalse()
        assertThat(opened.canExport).isTrue()
        assertThat(opened.offered()).containsExactly("소리", "txt", "srt", "vtt", "md", "json").inOrder()
        assertThat(state(hasText = true, hasMarks = true, picks = ExportPicks(includeMarks = true)).options.includeMarks).isTrue()
    }

    @Test
    fun `글이 없으면 북마크와 메모만 넣은 채로 열고 자막은 고를 수 없다`() {
        val opened = state(hasText = false, hasMarks = true)
        assertThat(opened.options.includeMarks).isTrue()
        assertThat(opened.canExport).isTrue()
        assertThat(opened.offered()).containsExactly("소리", "txt", "md", "json").inOrder()
        assertThat(state(hasText = false, hasMarks = true, picks = ExportPicks(text, includeMarks = false)).canExport).isFalse()
    }

    @Test
    fun `글도 북마크도 메모도 없으면 소리만 내보낸다`() {
        assertThat(state(hasText = false, hasMarks = false).offered()).containsExactly("소리")
        assertThat(state(hasText = false, hasMarks = false).canExport).isFalse()
        assertThat(state(hasText = false, hasMarks = false, picks = ExportPicks()).canExport).isTrue()
    }

    @Test
    fun `소리가 없는 녹음에는 소리를 보이지 않고 글을 골라 둔다`() {
        val opened = state(hasText = false, hasMarks = true, hasSound = false, picks = ExportPicks())
        assertThat(opened.choices).doesNotContain(ExportChoice.Audio)
        assertThat(opened.choice).isEqualTo(text)
        assertThat(opened.canExport).isTrue()
    }

    @Test
    fun `줄을 모두 지웠으면 고친 글로는 빈 파일을 내보내지 않는다`() {
        val subtitle = ExportChoice.Text(ExportFormat.SRT)
        fun canExport(picks: ExportPicks) = state(hasText = true, hasMarks = true, picks = picks, hasEditedText = false).canExport
        assertThat(canExport(ExportPicks(subtitle))).isFalse()
        assertThat(canExport(ExportPicks(subtitle, includeMarks = true))).isFalse()
        assertThat(canExport(ExportPicks(subtitle, version = TextVersion.ORIGINAL))).isTrue()
        assertThat(canExport(ExportPicks(text))).isFalse()
        assertThat(canExport(ExportPicks(text, includeMarks = true))).isTrue()
    }

    @Test
    fun `전사가 막 끝나 한 판의 글만 먼저 와도 북마크와 메모를 저절로 넣지 않는다`() {
        assertThat(state(hasText = false, hasMarks = true, hasEditedText = true).options.includeMarks).isFalse()
        assertThat(state(hasText = true, hasMarks = true, hasEditedText = false).options.includeMarks).isFalse()
    }

    @Test
    fun `소리가 있으면 처음에는 소리를 골라 둔다`() {
        assertThat(state(hasText = true, hasMarks = true, picks = ExportPicks()).choice).isEqualTo(ExportChoice.Audio)
    }
}
