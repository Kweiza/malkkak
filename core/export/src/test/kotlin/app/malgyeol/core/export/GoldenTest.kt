package app.malgyeol.core.export

import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import org.junit.Test

/**
 * 같은 회의를 형식과 옵션마다 내보낸 글을 `src/test/resources/golden` 의 파일과 통째로 견준다.
 *
 * 일부러 바꿨으면 `UPDATE_GOLDEN=1 ./gradlew :core:export:test` 로 다시 쓰고, 달라진 줄을 눈으로 확인한다.
 */
class GoldenTest {
    private val everything = ExportOptions()

    @Test fun `글`() = check("meeting.txt", ExportFormat.TXT, everything)
    @Test fun `SRT`() = check("meeting.srt", ExportFormat.SRT, everything)
    @Test fun `VTT`() = check("meeting.vtt", ExportFormat.VTT, everything)
    @Test fun `마크다운`() = check("meeting.md", ExportFormat.MARKDOWN, everything)
    @Test fun `JSON`() = check("meeting.json", ExportFormat.JSON, everything)

    @Test
    fun `이름은 빼고 원문으로`() {
        val options = ExportOptions(includeSpeakerNames = false)
        check("meeting-original-no-names.txt", ExportFormat.TXT, options, untouchedMeeting)
        check("meeting-original-no-names.json", ExportFormat.JSON, options, untouchedMeeting)
    }

    @Test
    fun `화자와 시각 없이 글만`() {
        val options = ExportOptions(includeSpeakers = false, includeTimestamps = false)
        check("meeting-text-only.txt", ExportFormat.TXT, options)
        check("meeting-text-only.md", ExportFormat.MARKDOWN, options)
        check("meeting-text-only.json", ExportFormat.JSON, options)
    }

    @Test
    fun `북마크와 메모까지`() {
        val options = ExportOptions(includeMarks = true)
        check("meeting-marks.txt", ExportFormat.TXT, options)
        check("meeting-marks.md", ExportFormat.MARKDOWN, options)
        check("meeting-marks.json", ExportFormat.JSON, options)
    }

    @Test
    fun `자막에는 북마크와 메모를 넣기로 해도 넣지 않는다`() {
        val options = ExportOptions(includeMarks = true)
        check("meeting.srt", ExportFormat.SRT, options)
        check("meeting.vtt", ExportFormat.VTT, options)
    }

    @Test
    fun `전사 없이 북마크와 메모만`() {
        val options = ExportOptions(includeMarks = true)
        val onlyMarks = meeting.copy(utterances = emptyList())
        check("marks.txt", ExportFormat.TXT, options, onlyMarks)
        check("marks.md", ExportFormat.MARKDOWN, options, onlyMarks)
        check("marks.json", ExportFormat.JSON, options, onlyMarks)
    }

    private fun check(name: String, format: ExportFormat, options: ExportOptions, document: ExportDocument = meeting) {
        val actual = document.render(format, options, labels)
        val golden = File("src/test/resources/golden", name)
        if (System.getenv("UPDATE_GOLDEN") == "1") golden.writeText(actual)
        assertWithMessage(name).that(actual).isEqualTo(golden.readText())
    }
}
