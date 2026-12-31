package app.malgyeol.core.database

import androidx.room3.Room
import app.malgyeol.core.database.model.LineSplit
import app.malgyeol.core.database.model.SpeakerPick
import app.malgyeol.core.database.model.TranscriptOptions
import app.malgyeol.core.database.model.TranscriptVersion
import app.malgyeol.core.database.model.person
import app.malgyeol.core.database.model.reverting
import app.malgyeol.core.database.model.spans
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

/** 빠진 말을 다시 들어 되찾은 단어의 표시가 끝까지 제 단어에 붙어 있는지. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecoveredWordsTest {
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

    private val lines = listOf(Said(0, "이제 시작할까요 네 좋아요"), Said(1, "피그마는 어디 있어요"))

    /** 「네 좋아요」와, 다음 사람의 「피그마는」. */
    private val recovered = setOf(2, 3, 4)

    private suspend fun read(version: TranscriptVersion = TranscriptVersion.CORRECTED) = transcripts.observe("a", version).first().lines
    private suspend fun marked(version: TranscriptVersion = TranscriptVersion.CORRECTED) =
        read(version).map { line -> line.spans().filter { it.isRecovered }.map { it.text } }

    @Test
    fun `화자를 나누기 전에도, 나눈 뒤 두 사람의 줄로 갈려도 제 단어에 붙어 있다`() = runTest {
        database.saveText("a", lines, recovered = recovered)
        assertThat(marked()).containsExactly(listOf("네", "좋아요", "피그마는"))
        val words = ProcessingRepository(database).words("a")
        assertThat(words.indices.filter { words[it].isRecovered }).containsExactlyElementsIn(recovered)

        val processing = ProcessingRepository(database)
        processing.finishDiarization(processing.next()!!, attributionOf(lines), now = 3)
        assertThat(marked()).containsExactly(listOf("네", "좋아요"), listOf("피그마는")).inOrder()
    }

    @Test
    fun `줄을 나누고 화자를 합치고 바꿔도 따라가고, 되돌려도 그대로다`() = runTest {
        database.saveTranscript("a", lines, recovered = recovered)
        val (first, second) = read()
        editor.split(first.id, LineSplit(3, "이제 시작할까요 네", "좋아요"), now = 5)
        assertThat(marked()).containsExactly(listOf("네"), listOf("좋아요"), listOf("피그마는")).inOrder()
        editor.setSpeaker(listOf(second.id), SpeakerPick.Existing(checkNotNull(first.speaker.person).id), now = 6)
        editor.mergeSpeakers(checkNotNull(second.speaker.person).id, checkNotNull(first.speaker.person).id, now = 7)
        assertThat(marked()).containsExactly(listOf("네"), listOf("좋아요"), listOf("피그마는")).inOrder()
        for (edit in transcripts.observeEdits("a").first()) editor.undo(edit.id, now = 8)
        assertThat(marked()).containsExactly(listOf("네", "좋아요"), listOf("피그마는")).inOrder()
    }

    @Test
    fun `사람이 고친 말만 표시가 없어지고, 고친 것을 되돌리면 다시 생기며, 원문에는 늘 있다`() = runTest {
        database.saveTranscript("a", lines, recovered = recovered)
        val edit = editor.setText(read()[0].id, "이제 시작할까요 네 좋습니다", now = 5)!!
        assertThat(marked()).containsExactly(listOf("네"), listOf("피그마는")).inOrder()
        assertThat(marked(TranscriptVersion.ORIGINAL)).containsExactly(listOf("네", "좋아요"), listOf("피그마는")).inOrder()
        editor.undo(edit, now = 6)
        assertThat(marked()).containsExactly(listOf("네", "좋아요"), listOf("피그마는")).inOrder()
    }

    @Test
    fun `자주 쓰는 단어로 바꿔 적힌 말도 되찾은 말로 남고, 다른 자리를 되돌려도 건드리지 않는다`() = runTest {
        val changes = listOf(Heard(0, 1, "이제", "인제"), Heard(4, 1, "피그마", "픽마는"))
        database.saveTranscript("a", lines, changes = changes, recovered = recovered)
        assertThat(read()[1].changes.single().word).isEqualTo("피그마")
        editor.revertWords(read().reverting { it.word == "이제" }, now = 5)
        assertThat(read()[0].text).isEqualTo("인제 시작할까요 네 좋아요")
        assertThat(marked()).containsExactly(listOf("네", "좋아요"), listOf("피그마는")).inOrder()
    }

    @Test
    fun `줄을 세울 때 고른 것을 그대로 되읽는다`() = runTest {
        database.saveText("a", lines)
        val processing = ProcessingRepository(database)
        assertThat(processing.options("없는 녹음")).isNull()
        for (options in listOf(
            TranscriptOptions(),
            TranscriptOptions(language = null, hasSpeakers = false, usesWords = false, rehearsMissed = true),
        )) {
            processing.enqueue("a", options, now = 5)
            assertThat(processing.options("a")).isEqualTo(options)
        }
    }
}
