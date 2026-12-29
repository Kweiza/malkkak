package app.malgyeol.core.database

import androidx.room3.Room
import app.malgyeol.core.common.ProcessSession
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.common.text.TermRule
import app.malgyeol.core.database.model.PortableTerm
import app.malgyeol.core.database.model.Term
import app.malgyeol.core.database.model.rulesFor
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
class DictionaryTest {
    @get:Rule val folder = TemporaryFolder()
    private lateinit var database: MalgyeolDatabase
    private lateinit var recordings: RecordingRepository
    private lateinit var dictionary: DictionaryRepository

    @Before
    fun setUp() {
        database = Room.databaseBuilder<MalgyeolDatabase>(RuntimeEnvironment.getApplication(), File(folder.root, "test.db").path)
            .configured(Dispatchers.IO)
            .build()
        recordings = RecordingRepository(database, ProcessSession("시험"), RecordingFiles(folder.root), Dispatchers.IO)
        dictionary = DictionaryRepository(database, recordings)
    }

    @After
    fun tearDown() = database.close()

    private suspend fun terms() = dictionary.observe().first()

    @Test
    fun `넣고 고치고 지우고 같은 용어는 합친다`() = runTest {
        dictionary.save(Term(0, " Figma ", listOf("피그마", " 피그마 ", "", "Figma"), null))
        dictionary.save(Term(0, "Figma", listOf("픽마"), null))
        val figma = terms().single()
        assertThat(figma.text to figma.heard.toSet()).isEqualTo("Figma" to setOf("피그마", "픽마"))
        dictionary.save(figma.copy(heard = listOf("피그마")))
        assertThat(terms().single().heard).containsExactly("피그마")
        dictionary.save(Term(0, "RAG", listOf("랙"), null))
        dictionary.save(terms().single { it.text == "RAG" }.copy(text = "Figma"))
        assertThat(terms().single().heard).containsExactly("피그마", "랙")
        dictionary.delete(terms().single().id)
        assertThat(terms()).isEmpty()
    }

    @Test
    fun `폴더에 정한 규칙은 그 폴더에만 쓰이고 폴더를 지워도 용어는 남는다`() = runTest {
        val work = recordings.createFolder("회사", now = 0)
        dictionary.save(Term(0, "Rack", listOf("랙"), null))
        dictionary.save(Term(0, "RAG", listOf("랙"), work))
        assertThat(terms().rulesFor(null)).containsExactly(TermRule("랙", "Rack"))
        assertThat(terms().rulesFor(work)).containsExactly(TermRule("랙", "RAG"), TermRule("랙", "Rack")).inOrder()
        recordings.deleteFolder(work)
        assertThat(terms().map { it.folderId }).containsExactly(null, null)
    }

    private val tricky = listOf(
        PortableTerm("Claude Code", listOf("클로드 코드", "쉼표, \"따옴표\""), null),
        PortableTerm("OpenLineage", listOf("오픈 리니지"), "데이터, 팀"),
    )

    @Test
    fun `어느 꼴로 내보내도 그대로 돌아온다`() = runTest {
        for (format in DictionaryFormat.entries) assertThat(DictionaryFormat.readAny(format.write(tricky))).isEqualTo(tricky)

        dictionary.import(tricky, now = 0)
        dictionary.import(tricky, now = 1) // 두 번 가져와도 늘지 않는다.
        assertThat(dictionary.export().map { it.copy(heard = it.heard.sorted()) }).isEqualTo(tricky.map { it.copy(heard = it.heard.sorted()) })
        assertThat(recordings.observeFolders().first().map { it.name }).containsExactly("데이터, 팀")
    }

    @Test
    fun `손으로 쓴 CSV 를 읽고 깨진 파일은 받지 않는다`() {
        assertThat(DictionaryFormat.readAny("피그마,Figma\n픽마,Figma\n\n랙,RAG,회사")).containsExactly(
            PortableTerm("Figma", listOf("피그마", "픽마"), null), PortableTerm("RAG", listOf("랙"), "회사"),
        ).inOrder()
        for (broken in listOf("한 칸뿐", "가,나,다,라", "\"닫지 않음,나", "{\"terms\": 3}", "{\"terms\":[{\"heard\":[]}]}", "피그마,")) {
            assertThat(DictionaryFormat.readAny(broken)).isNull()
        }
    }

    @Test
    fun `스프레드시트가 수식으로 실행할 칸은 막아서 내보내고 그대로 되읽는다`() {
        val terms = listOf(PortableTerm("=HYPERLINK(\"http://x\")", listOf("+82", "-1", "@이름", "'=작은따옴표", "'그냥"), "=폴더"))
        val csv = DictionaryFormat.CSV.write(terms)
        val cells = csv.lines().drop(1).flatMap { it.split(',') }.map { it.trim('"') }
        assertThat(cells.filter { it.isNotEmpty() && it.first() in "=+-@" }).isEmpty()
        assertThat(DictionaryFormat.readAny(csv)).isEqualTo(terms)
    }

    @Test
    fun `모르는 칸은 건너뛰고 끝없이 겹친 파일에도 죽지 않는다`() {
        val extra = """{"version":2,"terms":[{"term":"말결","note":{"a":[1]},"heard":["말껼"],"folder":null}]}"""
        assertThat(DictionaryFormat.readAny(extra)).containsExactly(PortableTerm("말결", listOf("말껼"), null))
        val deep = "[".repeat(1_000_000)
        assertThat(DictionaryFormat.readAny("""{"terms":$deep""")).isNull()
        assertThat(DictionaryFormat.readAny("""{"x":$deep""")).isNull()
    }
}
