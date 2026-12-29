package app.malgyeol.feature.transcript

import app.malgyeol.core.database.model.LineSpeaker
import app.malgyeol.core.database.model.TranscriptLine
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TranscriptLinesTest {
    private fun line(id: Long, start: Long) =
        TranscriptLine(id, start, start + 500, LineSpeaker.Pending, "말", emptyList())

    @Test
    fun `재생 위치에서 마지막으로 시작한 줄을 고른다`() {
        val lines = listOf(line(1, 1_000), line(2, 2_000), line(3, 2_000), line(4, 5_000))
        assertThat(lines.at(0)).isNull()
        assertThat(lines.at(999)).isNull()
        assertThat(lines.at(1_000)?.id).isEqualTo(1)
        assertThat(lines.at(1_999)?.id).isEqualTo(1)
        assertThat(lines.at(4_999)?.id).isEqualTo(3)
        assertThat(lines.at(5_000)?.id).isEqualTo(4)
        assertThat(lines.at(99_000)?.id).isEqualTo(4)
        assertThat(emptyList<TranscriptLine>().at(0)).isNull()
    }
}
