package app.malgyeol.core.database

import androidx.room3.Room
import app.malgyeol.core.common.ProcessSession
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.database.model.EditChange
import app.malgyeol.core.database.model.LinePlace
import app.malgyeol.core.database.model.LineSpeaker
import app.malgyeol.core.database.model.LineSplit
import app.malgyeol.core.database.model.NewRecording
import app.malgyeol.core.database.model.SpeakerPick
import app.malgyeol.core.database.model.TextChange
import app.malgyeol.core.database.model.Transcript
import app.malgyeol.core.database.model.TranscriptOptions
import app.malgyeol.core.database.model.TranscriptVersion
import app.malgyeol.core.database.model.UndoResult
import app.malgyeol.core.database.model.person
import app.malgyeol.core.inference.Attribution
import app.malgyeol.core.inference.ComputeDevice
import app.malgyeol.core.inference.Placement
import app.malgyeol.core.inference.RecognizedWord
import app.malgyeol.core.inference.SpokenUtterance
import app.malgyeol.core.inference.TranscriptPiece
import app.malgyeol.core.inference.WordSpeaker
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TranscriptEditorTest {
    @get:Rule val folder = TemporaryFolder()
    private lateinit var database: MalgyeolDatabase
    private lateinit var transcripts: TranscriptRepository
    private lateinit var editor: TranscriptEditor

    /** 화자 셋의 줄 넷. 셋째 줄은 추정이고 첫 단어가 화자 1 과 겹친다. */
    @Before
    fun setUp() = runTest {
        database = Room.databaseBuilder<MalgyeolDatabase>(RuntimeEnvironment.getApplication(), File(folder.root, "test.db").path)
            .configured(Dispatchers.IO)
            .build()
        transcripts = TranscriptRepository(database)
        editor = TranscriptEditor(database)
        RecordingRepository(database, ProcessSession("시험"), RecordingFiles(folder.root), Dispatchers.IO)
            .begin(NewRecording("a", "a", 0, null, 48_000, 1))
        val lines = listOf(0 to "이번 피그마 연동 됐나요", 1 to "네 피그마 됐어요", 2 to "저도 봤어요", 0 to "좋아요")
        val slots = lines.flatMap { (slot, text) -> text.split(' ').map { slot } }
        val words = lines.flatMap { it.second.split(' ') }.mapIndexed { i, text -> RecognizedWord(text, i * 1_000L, i * 1_000L + 800) }
        val processing = ProcessingRepository(database)
        processing.enqueue("a", TranscriptOptions(), now = 0)
        val transcribe = processing.next()!!
        val piece = TranscriptPiece(0, 160_000, words.joinToString(" ") { it.text }, words)
        processing.savePieces(transcribe.id, listOf(piece), 160_000, now = 1)
        processing.finishTranscription(transcribe.id, CPU, now = 2)
        var from = 0
        val utterances = lines.map { (slot, text) ->
            val count = text.split(' ').size
            SpokenUtterance(slot, from, count, 0, 0, words[from].startMillis, words[from + count - 1].endMillis).also { from += count }
        }
        val by = slots.mapIndexed { i, slot ->
            WordSpeaker(slot, 0.9f, isUncertain = slot == 2, isOverlapped = i == 7, otherSlot = if (i == 7) 0 else null)
        }
        processing.finishDiarization(processing.next()!!, CPU, Attribution(by, utterances), now = 3)
        original = read(TranscriptVersion.ORIGINAL)
        assertThat(read()).isEqualTo(original)
    }

    private lateinit var original: Transcript

    @After
    fun tearDown() = database.close()

    private suspend fun read(version: TranscriptVersion = TranscriptVersion.CORRECTED) = transcripts.observe("a", version).first()
    private suspend fun texts() = read().lines.map { it.text }
    private suspend fun numbers() = read().lines.map { it.speaker.person?.number }
    private suspend fun edits() = transcripts.observeEdits("a").first()
    private fun line(i: Int) = original.lines[i].id
    private fun speaker(number: Int) = original.speakers[number - 1].id

    // ---- 글 ----

    @Test
    fun `글을 고쳐도 원본은 그대로이고 기록을 따라 되돌린다`() = runTest {
        val first = editor.setText(line(0), " 이번  Figma 연동\n됐나요 ", now = 10)!!
        assertThat(editor.setText(line(0), "이번 Figma 연동 됐나요", now = 11)).isNull() // 같은 글이면 기록하지 않는다.
        val second = editor.setText(line(0), null, now = 12)!!
        val change = TextChange(LinePlace(line(0), 0), "이번 피그마 연동 됐나요", "이번 Figma 연동 됐나요")
        assertThat(edits().map { it.change }).containsExactly(
            EditChange.Text(TextChange(change.line, change.after, change.before)), EditChange.Text(change),
        ).inOrder()
        assertThat(read()).isEqualTo(original)

        assertThat(editor.undo(second, now = 13)).isEqualTo(UndoResult.ALL)
        assertThat(texts()[0]).isEqualTo("이번 Figma 연동 됐나요")
        assertThat(read(TranscriptVersion.ORIGINAL)).isEqualTo(original)
        assertThat(editor.undo(first, now = 14)).isEqualTo(UndoResult.ALL)
        assertThat(editor.undo(first, now = 15)).isEqualTo(UndoResult.NOTHING)
        assertThat(read()).isEqualTo(original)
        assertThat(edits().map { it.isUndone }).containsExactly(true, true)
    }

    @Test
    fun `원문과 같은 글로 고치면 고치지 않은 것이고 빈 글은 지운 줄이다`() = runTest {
        editor.setText(line(1), "네 맞아요", now = 10)
        editor.setText(line(1), original.lines[1].originalText, now = 11)
        assertThat(read().lines[1].isTextEdited).isFalse()
        editor.setText(line(1), "  ", now = 12)
        assertThat(read().lines[1].isRemoved).isTrue()
        assertThat(read().lines[1].originalText).isEqualTo("네 피그마 됐어요")
    }

    @Test
    fun `용어 바꾸기는 한 번에 되돌리되 그 뒤에 고친 줄은 건드리지 않는다`() = runTest {
        val changes = listOf(
            TextChange(LinePlace(line(0), 0), "이번 피그마 연동 됐나요", "이번 Figma 연동 됐나요"),
            TextChange(LinePlace(line(1), 0), "네 피그마 됐어요", "네 Figma 됐어요"),
            TextChange(LinePlace(line(2), 0), "고르는 사이에 바뀐 글", "엉뚱한 글"),
        )
        val edit = editor.replaceTerms(changes, now = 10)!!
        assertThat((edits().single().change as EditChange.Terms).changes).hasSize(2)
        editor.setText(line(1), "네 Figma 다 됐어요", now = 11)
        assertThat(editor.undo(edit, now = 12)).isEqualTo(UndoResult.PARTLY)
        assertThat(texts()).containsExactly("이번 피그마 연동 됐나요", "네 Figma 다 됐어요", "저도 봤어요", "좋아요").inOrder()
    }

    // ---- 화자 ----

    @Test
    fun `사람이 정한 화자는 확정이고 모델이 고른 화자로 돌아갈 수 있다`() = runTest {
        assertThat(original.lines[2].speaker).isInstanceOf(LineSpeaker.Likely::class.java)
        assertThat(original.lines[2].words.map { it.otherSpeaker?.number }).containsExactly(1, null).inOrder()

        editor.setSpeaker(listOf(line(2)), SpeakerPick.Existing(speaker(3)), now = 10)
        val confirmed = read().lines[2]
        assertThat(confirmed.speaker).isEqualTo(LineSpeaker.Known(original.speakers[2]))
        assertThat(confirmed.words.none { it.isSpeakerUncertain }).isTrue()
        assertThat(confirmed.words[0].isOverlapped).isTrue()

        // 겹쳐 말하던 상대의 줄로 바꾸면 원래 화자가 상대가 된다.
        editor.setSpeaker(listOf(line(2)), SpeakerPick.Existing(speaker(1)), now = 11)
        assertThat(read().lines[2].words[0].otherSpeaker?.number).isEqualTo(3)
        editor.setSpeaker(listOf(line(2)), SpeakerPick.Unknown, now = 12)
        assertThat(read().lines[2].speaker).isEqualTo(LineSpeaker.Unknown)
        editor.setSpeaker(listOf(line(2)), SpeakerPick.ByModel, now = 13)
        assertThat(read()).isEqualTo(original)
    }

    @Test
    fun `글과 화자를 차례로 고쳤으면 어느 쪽이든 따로 되돌린다`() = runTest {
        val text = editor.setText(line(0), "글", now = 10)!!
        editor.setSpeaker(listOf(line(0)), SpeakerPick.Existing(speaker(2)), now = 11)
        assertThat(editor.undo(text, now = 12)).isEqualTo(UndoResult.ALL)
        assertThat(texts()[0]).isEqualTo("이번 피그마 연동 됐나요")
        assertThat(numbers()).containsExactly(2, 2, 3, 1).inOrder()
    }

    @Test
    fun `한 화자를 둘로 나누고 되돌리면 새 화자가 사라진다`() = runTest {
        val edit = editor.setSpeaker(listOf(line(0), line(3)), SpeakerPick.New, now = 10)!!
        assertThat(numbers()).containsExactly(4, 2, 3, 4).inOrder()
        assertThat(read().speakers.map { it.number }).containsExactly(1, 2, 3, 4).inOrder()
        editor.undo(edit, now = 11)
        assertThat(read()).isEqualTo(original)
        editor.setSpeaker(listOf(line(3)), SpeakerPick.New, now = 12)
        assertThat(numbers()).containsExactly(1, 2, 3, 4).inOrder() // 5 로 건너뛰지 않는다.
    }

    @Test
    fun `되돌리면 다시 나타날 화자를 다른 사람에게 쓰지 않는다`() = runTest {
        editor.setSpeaker(listOf(line(0)), SpeakerPick.New, now = 10)
        val moved = editor.setSpeaker(listOf(line(0)), SpeakerPick.Existing(speaker(1)), now = 11)!!
        editor.setSpeaker(listOf(line(3)), SpeakerPick.New, now = 12)
        editor.undo(moved, now = 13)
        val people = read().lines.map { it.speaker.person?.id }
        assertThat(people[0]).isNotEqualTo(people[3])
    }

    @Test
    fun `이름을 붙이고 합치고 푼다`() = runTest {
        editor.renameSpeaker(speaker(1), " 박준성 ", now = 10)
        val merge = editor.mergeSpeakers(speaker(3), speaker(1), now = 11)!!
        val merged = read()
        assertThat(merged.speakers.map { it.number to it.name }).containsExactly(1 to "박준성", 2 to null).inOrder()
        assertThat(merged.merged.getValue(speaker(1)).map { it.number }).containsExactly(3)
        assertThat(numbers()).containsExactly(1, 2, 1, 1).inOrder()
        assertThat(merged.lines[2].words[0].isOverlapped).isFalse() // 한 사람이 혼자 겹쳐 말할 수 없다.
        assertThat(read(TranscriptVersion.ORIGINAL).lines.map { it.speaker.person?.number }).containsExactly(1, 2, 3, 1).inOrder()

        editor.unmergeSpeaker(speaker(3), now = 12)
        assertThat(numbers()).containsExactly(1, 2, 3, 1).inOrder()
        assertThat(editor.undo(merge, now = 13)).isEqualTo(UndoResult.NOTHING)
        editor.renameSpeaker(speaker(1), "", now = 14)
        assertThat(read().speakers[0].name).isNull()
    }

    @Test
    fun `거듭 합쳐도 서로를 가리키지 않는다`() = runTest {
        editor.mergeSpeakers(speaker(3), speaker(2), now = 10)
        editor.mergeSpeakers(speaker(2), speaker(1), now = 11)
        assertThat(numbers()).containsExactly(1, 1, 1, 1).inOrder()
        assertThat(read().merged.getValue(speaker(1)).map { it.number }).containsExactly(2, 3).inOrder()
        assertThat(editor.mergeSpeakers(speaker(1), speaker(3), now = 12)).isNull()

        // 풀었다가 거꾸로 합친 뒤에 「풀기」를 되돌리면 고리가 생길 수 있다.
        val unmerge = editor.unmergeSpeaker(speaker(2), now = 13)!!
        editor.mergeSpeakers(speaker(1), speaker(2), now = 14)
        assertThat(editor.undo(unmerge, now = 15)).isEqualTo(UndoResult.NOTHING)
        assertThat(numbers()).containsExactly(2, 2, 2, 2).inOrder()
    }

    // ---- 줄 나누기 ----

    @Test
    fun `줄을 나누면 단어 시각을 따라 둘이 되고 되돌리면 하나가 된다`() = runTest {
        editor.setText(line(0), "이번 Figma 연동 됐나요", now = 9)
        val split = editor.split(line(0), LineSplit(2, "이번 Figma", "연동 됐나요"), now = 10)!!
        val lines = read().lines
        assertThat(lines.map { it.text }).containsExactly("이번 Figma", "연동 됐나요", "네 피그마 됐어요", "저도 봤어요", "좋아요").inOrder()
        assertThat(lines.take(2).map { it.startMillis to it.endMillis }).containsExactly(0L to 1_800L, 2_000L to 3_800L).inOrder()
        assertThat(lines.take(2).map { it.isTextEdited }).containsExactly(true, false).inOrder()
        assertThat(read(TranscriptVersion.ORIGINAL)).isEqualTo(original)
        assertThat(editor.setText(line(0), "보이지 않는 줄", now = 11)).isNull()

        val part = editor.setSpeaker(listOf(lines[1].id), SpeakerPick.Existing(speaker(2)), now = 12)!!
        assertThat(editor.undo(split, now = 13)).isEqualTo(UndoResult.NOTHING) // 나눈 줄을 또 고쳤다.
        editor.undo(part, now = 14)
        assertThat(editor.undo(split, now = 15)).isEqualTo(UndoResult.ALL)
        assertThat(texts()[0]).isEqualTo("이번 Figma 연동 됐나요")
        assertThat(edits().map { it.change::class }).containsExactly(EditChange.Split::class, EditChange.Text::class).inOrder()
    }

    @Test
    fun `단어가 하나도 안 남는 자리에서는 나누지 않는다`() = runTest {
        for (at in listOf(0, 4, 9)) assertThat(editor.split(line(0), LineSplit(at, "가", "나"), now = 10)).isNull()
        assertThat(edits()).isEmpty()
    }

    private companion object {
        val CPU = Placement(ComputeDevice.CPU, 0.0)
    }
}
