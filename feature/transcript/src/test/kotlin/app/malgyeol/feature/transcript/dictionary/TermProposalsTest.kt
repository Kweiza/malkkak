package app.malgyeol.feature.transcript.dictionary

import app.malgyeol.core.common.text.TermRule
import app.malgyeol.core.database.model.LineChange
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
    fun `받아 적을 때 바꾼 자리와 거기서 되돌린 자리는 다시 권하지 않는다`() {
        fun change(start: Int, isReverted: Boolean) = LineChange(start, "말결", "말껼", "말껼", start, start + 2, isReverted)
        val line = line(1, "말결 말껼 말껼").copy(changes = listOf(change(0, isReverted = false), change(3, isReverted = true)))
        assertThat(listOf(line).proposals(rules + TermRule("말결", "MalGyeol")).map { it.match.start }).containsExactly(6)
    }

    @Test
    fun `이번에 바로잡은 말만 원문에서 뽑는다`() {
        val fixed = TermRule("유남국장", "윤아 그룹장")
        val line = line(1, "유남국장이 피그마를 오늘 봤다")
        assertThat(line.newlyFixed("윤아 그룹장이 피그마를 오늘 봤다")).containsExactly(fixed)
        // 이름을 두 번에 걸쳐 고쳤다.
        assertThat(line.copy(text = "윤아 국장이 피그마를 오늘 봤다").newlyFixed("윤아 그룹장이 피그마를 오늘 봤다")).containsExactly(fixed)
        // 앞서 고친 이름은 다시 내지 않는다.
        val once = line.copy(text = "윤아 그룹장이 피그마를 오늘 봤다")
        assertThat(once.newlyFixed("윤아 그룹장이 Figma를 오늘 봤다")).containsExactly(TermRule("피그마", "Figma"))
        assertThat(once.newlyFixed(line.text)).isEmpty() // 손으로 원문을 되살렸다.
        assertThat(line(1, "", LineSpeaker.Unknown).copy(text = "유남국장이 왔다").newlyFixed("윤아 그룹장이 왔다")).isEmpty() // 전사하지 못해 사람이 적은 줄
    }

    @Test
    fun `아직 고칠 수 없는 줄은 내놓지 않는다`() {
        assertThat(listOf(line(1, "말껼", LineSpeaker.Pending)).proposals(rules)).isEmpty()
    }
}
