package app.malgyeol.core.database

import androidx.room3.Room
import app.malgyeol.core.common.ProcessSession
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.common.text.findText
import app.malgyeol.core.database.model.LinePlace
import app.malgyeol.core.database.model.LineSpeaker
import app.malgyeol.core.database.model.LineSplit
import app.malgyeol.core.database.model.SpeakerPick
import app.malgyeol.core.database.model.TextChange
import app.malgyeol.core.database.model.TranscriptOptions
import app.malgyeol.core.database.model.person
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

/** 모든 녹음을 가로질러 읽는 것. 녹음 하나를 열어 본 결과와 늘 같아야 한다. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TranscriptSearchTest {
    @get:Rule val folder = TemporaryFolder()
    private lateinit var database: MalgyeolDatabase
    private val transcripts by lazy { TranscriptRepository(database) }
    private val editor by lazy { TranscriptEditor(database) }

    @Before
    fun setUp() {
        database = Room.databaseBuilder<MalgyeolDatabase>(RuntimeEnvironment.getApplication(), File(folder.root, "test.db").path)
            .configured(Dispatchers.IO)
            .build()
    }

    @After
    fun tearDown() = database.close()

    private suspend fun find(query: String, vararg expanded: String) = transcripts.observeFound(query, expanded.toSet()).first()

    /** 찾은 줄에서 표시할 글자만. */
    private suspend fun marked(query: String) = find(query).mapValues { (_, found) ->
        found.lines.map { line -> findText(line.text, query).first().let { line.text.substring(it.start, it.end) } }
    }

    private suspend fun lines(id: String) = transcripts.observe(id).first().lines
    private suspend fun lineOf(id: String, i: Int) = lines(id)[i].id

    // ---- 찾기 ----

    @Test
    fun `조사가 붙거나 띄어쓰기가 달라도 말 가운데에서 찾는다`() = runTest {
        database.saveTranscript("a", listOf(Said(0, "다음 주 까지 예산안을 정리해 주세요"), Said(1, "좋아요")))
        database.saveTranscript("b", listOf(Said(0, "오늘은 Figma 이야기만 해요")))
        assertThat(marked("예산")).containsExactly("a", listOf("예산"))
        assertThat(marked("산안")).containsExactly("a", listOf("산안"))
        assertThat(marked("다음주까지")).containsExactly("a", listOf("다음 주 까지"))
        assertThat(marked(" 정리 해주 ")).containsExactly("a", listOf("정리해 주"))
        assertThat(marked("figMA이")).containsExactly("b", listOf("Figma 이"))
        assertThat(marked("요")).containsExactly("a", listOf("요", "요"), "b", listOf("요"))
        assertThat(marked("없는 말")).isEmpty()
        assertThat(marked("  ")).isEmpty()
    }

    @Test
    fun `특수 문자와 영문이 아닌 대문자도 적힌 그대로 찾는다`() = runTest {
        database.saveTranscript("a", listOf(Said(0, "매출 100% 달성"), Said(0, "a_b 'c' Ä")))
        assertThat(marked("100%")).containsExactly("a", listOf("100%"))
        assertThat(marked("%")).containsExactly("a", listOf("%"))
        assertThat(marked("a_b")).containsExactly("a", listOf("a_b"))
        assertThat(marked("'c' ä")).isEmpty()
        assertThat(marked("'c' Ä")).containsExactly("a", listOf("'c' Ä"))
    }

    @Test
    fun `지금 보이는 글에서 찾는다`() = runTest {
        database.saveTranscript("a", listOf(Said(0, "이번 피그마 연동"), Said(1, "네 피그마 좋아요"), Said(0, "다음 회의")))
        val first = lineOf("a", 0)
        editor.setText(first, "이번 주 디자인 연동", now = 10)
        assertThat(find("피그마").getValue("a").lines.map { it.text }).containsExactly("네 피그마 좋아요")
        assertThat(marked("디자인")).containsKey("a")
        editor.setText(first, "이번\n주\t디자인", now = 10)
        assertThat(marked("이번주디자인")).containsExactly("a", listOf("이번 주 디자인"))

        val terms = editor.replaceTerms(listOf(TextChange(LinePlace(lineOf("a", 1), 0), "네 피그마 좋아요", "네 Figma 좋아요")), now = 11)!!
        assertThat(marked("피그마")).isEmpty()
        assertThat(marked("figma")).containsKey("a")
        editor.undo(terms, now = 12)
        assertThat(marked("피그마")).containsKey("a")

        // 지운 줄은 보이지 않는다.
        editor.setText(lineOf("a", 2), "", now = 13)
        assertThat(marked("회의")).isEmpty()
    }

    @Test
    fun `나눈 줄은 나눈 뒤의 줄로 찾고 누가 말했는지도 그 줄을 따른다`() = runTest {
        database.saveTranscript("a", listOf(Said(0, "예산 회의 예산 정리")))
        editor.split(lineOf("a", 0), LineSplit(2, "예산 회의", "예산 정리"), now = 10)
        val second = lines("a")[1]
        editor.setSpeaker(listOf(second.id), SpeakerPick.New, now = 11)
        val found = find("예산").getValue("a")
        assertThat(found.total).isEqualTo(2)
        assertThat(found.lines.map { it.id }).isEqualTo(lines("a").map { it.id })
        assertThat(found.lines.map { it.startMillis }).containsExactly(0L, 2_000L).inOrder()
        assertThat(found.lines.map { it.speaker.person?.number }).containsExactly(1, 2).inOrder()
        assertThat(find("예산 회의 예산")).isEmpty()
    }

    @Test
    fun `화자는 결과 화면과 같다`() = runTest {
        val said = listOf(Said(0, "예산 하나"), Said(1, "예산 둘"), Said(2, "예산 셋"), Said(null, "예산 넷"))
        database.saveTranscript("a", said) { _, slot -> plainSpeaker(slot).copy(isUncertain = slot == 1) }
        val speakers = transcripts.observe("a").first().speakers
        editor.renameSpeaker(speakers[0].id, "박준성", now = 10)
        editor.mergeSpeakers(speakers[2].id, speakers[0].id, now = 11)
        suspend fun found() = find("예산", "a").getValue("a").lines.map { it.speaker }
        assertThat(found()).isEqualTo(lines("a").map { it.speaker })
        assertThat(found()[1]).isInstanceOf(LineSpeaker.Likely::class.java)
        assertThat(found().map { it.person?.name }).containsExactly("박준성", null, "박준성", null).inOrder()
        editor.setSpeaker(listOf(lineOf("a", 1)), SpeakerPick.Existing(speakers[1].id), now = 12)
        assertThat(found()).isEqualTo(lines("a").map { it.speaker })
        assertThat(found()[1]).isInstanceOf(LineSpeaker.Known::class.java)
    }

    @Test
    fun `화자를 나누기 전에도 찾는다`() = runTest {
        database.saveText("a", listOf(Said(0, "예산 정리")))
        val found = find("예산").getValue("a").lines.single()
        assertThat(found.speaker).isEqualTo(LineSpeaker.Pending)
        assertThat(found.id).isEqualTo(lineOf("a", 0))
        assertThat(found.startMillis).isEqualTo(lines("a").single().startMillis)
    }

    @Test
    fun `많이 나오면 앞의 셋만 먼저 주고 펼친 녹음은 모두 준다`() = runTest {
        for (id in listOf("a", "b")) database.saveTranscript(id, List(5) { Said(0, "예산 $it") })
        val found = find("예산", "b")
        assertThat(found.mapValues { it.value.total }).containsExactly("a", 5, "b", 5)
        assertThat(found.getValue("a").lines.map { it.text }).containsExactly("예산 0", "예산 1", "예산 2").inOrder()
        assertThat(found.getValue("b").lines).hasSize(5)
    }

    @Test
    fun `지운 녹음은 나오지 않는다`() = runTest {
        for (id in listOf("a", "b")) database.saveTranscript(id, listOf(Said(0, "예산")))
        RecordingRepository(database, ProcessSession("시험"), RecordingFiles(folder.root), Dispatchers.IO).delete("a")
        assertThat(find("예산").keys).containsExactly("b")
        assertThat(transcripts.observeSpeakerCounts().first().keys).containsExactly("b")
    }

    // ---- 화자 수 ----

    @Test
    fun `화자 수는 합치고 떼고 나누는 대로 결과 화면과 함께 바뀐다`() = runTest {
        database.saveTranscript("a", listOf(Said(0, "하나"), Said(1, "둘"), Said(2, "셋"), Said(0, "넷")))
        suspend fun count(): Int {
            val counted = transcripts.observeSpeakerCounts().first().getValue("a")
            assertThat(counted).isEqualTo(transcripts.observe("a").first().speakers.size)
            return counted
        }
        assertThat(count()).isEqualTo(3)
        val speakers = transcripts.observe("a").first().speakers
        val merge = editor.mergeSpeakers(speakers[1].id, speakers[0].id, now = 10)!!
        assertThat(count()).isEqualTo(2)
        editor.undo(merge, now = 11)
        assertThat(count()).isEqualTo(3)
        editor.mergeSpeakers(speakers[1].id, speakers[0].id, now = 12)
        editor.unmergeSpeaker(speakers[1].id, now = 13)
        assertThat(count()).isEqualTo(3)
        // 한 화자의 줄을 떼어 새 화자로 두고, 다시 되돌린다.
        val split = editor.setSpeaker(listOf(lineOf("a", 3)), SpeakerPick.New, now = 14)!!
        assertThat(count()).isEqualTo(4)
        // 사람이 만든 화자에 모델의 화자를 합쳐도 센다.
        val made = lines("a")[3].speaker.person!!.id
        editor.mergeSpeakers(speakers[2].id, made, now = 15)
        assertThat(count()).isEqualTo(3)
        editor.undo(split, now = 16)
        assertThat(count()).isEqualTo(3)
    }

    @Test
    fun `화자를 나누지 않은 녹음은 세지 않는다`() = runTest {
        database.saveText("아직", listOf(Said(0, "하나")))
        database.saveText("안 나눔", listOf(Said(null, "하나 둘")), options = TranscriptOptions(hasSpeakers = false))
        assertThat(transcripts.observeSpeakerCounts().first()).isEmpty()
        // 그래도 사람이 화자를 붙이면 센다.
        editor.setSpeaker(listOf(lineOf("안 나눔", 0)), SpeakerPick.New, now = 10)
        assertThat(transcripts.observeSpeakerCounts().first()).containsExactly("안 나눔", 1)
        assertThat(lines("안 나눔").single().speaker.person?.number).isEqualTo(1)
    }
}
