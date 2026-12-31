package app.malgyeol.core.database

import androidx.room3.Room
import app.malgyeol.core.common.ProcessSession
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.database.model.EditChange
import app.malgyeol.core.database.model.LineChange
import app.malgyeol.core.database.model.LineSplit
import app.malgyeol.core.database.model.NewRecording
import app.malgyeol.core.database.model.RunStage
import app.malgyeol.core.database.model.TranscriptOptions
import app.malgyeol.core.database.model.TranscriptVersion
import app.malgyeol.core.database.model.UndoResult
import app.malgyeol.core.database.model.reverting
import app.malgyeol.core.inference.RecognizedWord
import app.malgyeol.core.inference.TranscriptPiece
import app.malgyeol.core.inference.WordChange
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

/** 받아 적을 때 자주 쓰는 단어로 바꿔 적은 곳을 보고 되돌린다. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WordChangesTest {
    @get:Rule val folder = TemporaryFolder()
    private lateinit var database: MalgyeolDatabase
    private lateinit var transcripts: TranscriptRepository
    private lateinit var editor: TranscriptEditor

    @Before
    fun setUp() {
        database = Room.databaseBuilder<MalgyeolDatabase>(RuntimeEnvironment.getApplication(), File(folder.root, "test.db").path)
            .configured(Dispatchers.IO)
            .build()
        transcripts = TranscriptRepository(database)
        editor = TranscriptEditor(database)
    }

    @After
    fun tearDown() = database.close()

    private val lines = listOf(Said(0, "이제 Figma를 열고 Claude Code에서"), Said(1, "Figma는 어디 있어요"))
    private val changes = listOf(
        Heard(1, 1, "Figma", "피그마를"), Heard(3, 2, "Claude Code", "클로드 코드에서"), Heard(5, 1, "Figma", "픽마는"),
    )

    private suspend fun read(version: TranscriptVersion = TranscriptVersion.CORRECTED) = transcripts.observe("a", version).first().lines
    private suspend fun texts() = read().map { it.text }

    /** 줄마다 (자리에 적힌 말, 들린 말, 되돌렸는지). */
    private suspend fun places() = read().map { line -> line.changes.map { Triple(line.text.substring(it.start, it.end), it.heard, it.isReverted) } }
    private suspend fun revert(pick: (LineChange) -> Boolean) = editor.revertWords(read().reverting(pick), now = 5)

    @Test
    fun `화자를 나누기 전에도 나눈 뒤에도 바뀐 자리와 들린 말이 있다`() = runTest {
        database.saveText("a", lines, changes = changes)
        assertThat(places()).containsExactly(
            listOf(Triple("Figma를", "피그마를", false), Triple("Claude Code에서", "클로드 코드에서", false), Triple("Figma는", "픽마는", false)),
        )
        database.saveTranscript("b", lines, changes = changes)
        assertThat(transcripts.observe("b").first().lines.map { line -> line.changes.map { it.id to it.word } })
            .containsExactly(listOf(0 to "Figma", 1 to "Claude Code"), listOf(2 to "Figma")).inOrder()
    }

    @Test
    fun `하나만 또는 그 단어를 모두 되돌리고, 기록에서 다시 살린다`() = runTest {
        database.saveTranscript("a", lines, changes = changes)
        val original = read(TranscriptVersion.ORIGINAL)
        val one = revert { it.id == 1 }!!
        assertThat(texts()).containsExactly("이제 Figma를 열고 클로드 코드에서", "Figma는 어디 있어요").inOrder()
        assertThat(places()[0].map { it.third }).containsExactly(false, true).inOrder()
        val all = revert { it.word == "Figma" }!!
        assertThat(texts()).containsExactly("이제 피그마를 열고 클로드 코드에서", "픽마는 어디 있어요").inOrder()
        assertThat(revert { true }).isNull() // 더 되돌릴 것이 없다.

        // 엔진이 낸 것은 그대로다.
        assertThat(read(TranscriptVersion.ORIGINAL)).isEqualTo(original)
        val edits = transcripts.observeEdits("a").first()
        assertThat(edits.map { it.id }).containsExactly(all, one).inOrder()
        assertThat((edits.first().change as EditChange.Reverted).changes.map { it.after })
            .containsExactly("이제 피그마를 열고 클로드 코드에서", "픽마는 어디 있어요").inOrder()
        assertThat(editor.undo(all, now = 6)).isEqualTo(UndoResult.ALL)
        assertThat(editor.undo(one, now = 7)).isEqualTo(UndoResult.ALL)
        assertThat(read()).isEqualTo(original)
    }

    @Test
    fun `글을 고치거나 줄을 나눠도 남은 자리는 따라온다`() = runTest {
        database.saveTranscript("a", lines, changes = changes)
        editor.setText(read()[0].id, "자, 이제 Figma를 켜고 Claude Code에서", now = 5)
        assertThat(places()[0]).containsExactly(Triple("Figma를", "피그마를", false), Triple("Claude Code에서", "클로드 코드에서", false)).inOrder()
        editor.split(read()[0].id, LineSplit(3, "자, 이제 Figma를 켜고", "Claude Code에서"), now = 6)
        assertThat(places().take(2)).containsExactly(
            listOf(Triple("Figma를", "피그마를", false)), listOf(Triple("Claude Code에서", "클로드 코드에서", false)),
        ).inOrder()
        editor.setText(read()[0].id, "이제 그걸 켜고", now = 7)
        assertThat(places()[0]).isEmpty()
    }

    @Test
    fun `두 사람의 말에 걸친 자리는 나눠 갖고 함께 되돌린다`() = runTest {
        val across = listOf(Said(0, "저는 Claude"), Said(1, "Code를 써요 GitHub"), Said(0, "Actions 도요"))
        database.saveTranscript("a", across, changes = listOf(Heard(1, 2, "Claude Code", "클로드 코드를"), Heard(4, 2, "GitHub Actions", "깃허브액션즈")))
        assertThat(places()).containsExactly(
            listOf(Triple("Claude", "클로드 코드를", false)),
            listOf(Triple("Code를", "클로드 코드를", false), Triple("GitHub", "깃허브액션즈", false)),
            listOf(Triple("Actions", "깃허브액션즈", false)),
        ).inOrder()
        val edit = revert { true }!!
        assertThat(texts()).containsExactly("저는 클로드", "코드를 써요 깃허브액션즈", "도요").inOrder()
        editor.undo(edit, now = 6)
        assertThat(texts()).isEqualTo(across.map { it.text })
    }

    @Test
    fun `시각을 맞추지 못한 구간에서도 되돌린다`() = runTest {
        database.saveText("b", listOf(Said(null, "첫 녹음")))
        recordings().begin(NewRecording("a", "a", 0, null, 48_000, 1))
        val processing = ProcessingRepository(database)
        processing.enqueue("a", TranscriptOptions(hasSpeakers = false), now = 0)
        val run = checkNotNull(database.processing().run("a", RunStage.TRANSCRIBE))
        val timed = TranscriptPiece(0, 16_000, "Jira 봐요", listOf(RecognizedWord("Jira", 0, 400), RecognizedWord("봐요", 500, 900)),
            changes = listOf(WordChange("Jira", "지라", 0, 4, 0, 1, -1f)))
        val untimed = TranscriptPiece(16_000, 32_000, " 또 Figma를 봐요", emptyList(), changes = listOf(WordChange("Figma", "피그마를", 3, 9, null, 0, -1f)))
        processing.savePieces(run.id, listOf(timed, untimed, timed.copy(beginSample = 32_000, endSample = 48_000)), 48_000, CPU, now = 1)
        val words = processing.words("a")
        processing.finishDiarization(run, attributionOf(listOf(Said(null, words.joinToString(" ") { it.text }))), now = 2)
        assertThat(places().flatten().map { it.first }).containsExactly("Jira", "Jira", "Figma를")
        revert { it.word == "Figma" || it.id == 2 }
        assertThat(texts()).containsExactly("Jira 봐요 지라 봐요", "또 피그마를 봐요")
    }

    private fun recordings() = RecordingRepository(
        database, ProcessSession("시험"), RecordingFiles(folder.root), Dispatchers.IO,
    )
}
