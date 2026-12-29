package app.malgyeol.feature.transcript.dictionary

import app.malgyeol.core.common.text.TermRule
import app.malgyeol.core.database.model.LineSpeaker
import app.malgyeol.core.database.model.TranscriptLine
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TermProposalsTest {
    private fun line(id: Long, text: String, speaker: LineSpeaker = LineSpeaker.Unknown) =
        TranscriptLine(id, id * 1_000, id * 1_000 + 900, speaker, text, words = emptyList())

    private val rules = listOf(TermRule("말껼", "말결"))

    @Test
    fun `고른 자리만 줄마다 모아 바꾼다`() {
        val proposals = listOf(line(1, "말껼은 말껼이다"), line(2, "다른 줄"), line(3, "새 말껼")).proposals(rules)
        assertThat(proposals.map { it.line.id }).containsExactly(1L, 1L, 3L).inOrder()
        assertThat(proposals[1].before + "[" + proposals[1].matched + "]" + proposals[1].after).isEqualTo("말껼은 [말껼]이다")
        assertThat(proposals.drop(1).toChanges().map { it.after }).containsExactly("말껼은 말결이다", "새 말결").inOrder()
        assertThat(emptyList<TermProposal>().toChanges()).isEmpty()
    }

    @Test
    fun `아직 고칠 수 없는 줄은 내놓지 않는다`() {
        assertThat(listOf(line(1, "말껼", LineSpeaker.Pending)).proposals(rules)).isEmpty()
    }
}
