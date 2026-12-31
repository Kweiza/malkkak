package app.malgyeol.core.database

import androidx.room3.Room
import app.malgyeol.core.common.ProcessSession
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.common.text.TermRule
import app.malgyeol.core.database.entity.DictionaryAliasEntity
import app.malgyeol.core.database.entity.DictionaryTermEntity
import app.malgyeol.core.database.model.ImportResult
import app.malgyeol.core.database.model.NewRecording
import app.malgyeol.core.database.model.PortableTerm
import app.malgyeol.core.database.model.Term
import app.malgyeol.core.database.model.TermRefusal
import app.malgyeol.core.database.model.TermRefusal.Reason
import app.malgyeol.core.database.model.rulesFor
import app.malgyeol.core.inference.ListedWord
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.text.Normalizer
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
        // 엔진의 규칙은 엔진 시험이 본다. 여기서는 소리가 둘은 있어야 한다는 것만 흉내 낸다.
        dictionary = DictionaryRepository(database, recordings) { text ->
            Normalizer.normalize(text, Normalizer.Form.NFD).count(Char::isLetterOrDigit) >= 2
        }
    }

    private suspend fun save(text: String, vararg heard: String, folderId: Long? = null) = dictionary.save(Term(0, text, heard.toList(), folderId))

    @After
    fun tearDown() = database.close()

    private suspend fun terms() = dictionary.observe().first()

    @Test
    fun `넣고 고치고 지우고 같은 단어는 합친다`() = runTest {
        dictionary.save(Term(0, " Figma ", listOf("피그마", " 피그마 ", "", "Figma"), null))
        dictionary.save(Term(0, "Figma", listOf("픽마"), null))
        val figma = terms().single()
        assertThat(figma.text to figma.heard.toSet()).isEqualTo("Figma" to setOf("피그마", "픽마"))
        dictionary.save(figma.copy(heard = listOf("피그마")))
        assertThat(terms().single().heard).containsExactly("피그마")
        save("RAG", "랙")
        dictionary.save(terms().single { it.text == "RAG" }.copy(text = "Figma"))
        assertThat(terms().single().heard).containsExactly("피그마", "랙")
        dictionary.delete(terms().single().id)
        assertThat(terms()).isEmpty()
    }

    @Test
    fun `받지 않는 말은 까닭을 알리고 아무것도 바꾸지 않는다`() = runTest {
        assertThat(save("ㅋ")).isEqualTo(TermRefusal(Reason.TOO_SHORT, "ㅋ"))
        assertThat(save(" ")).isEqualTo(TermRefusal(Reason.TOO_SHORT, ""))
        assertThat(save("Figma", "피그마", "!")).isEqualTo(TermRefusal(Reason.TOO_SHORT, "!"))
        assertThat(save("김민중 → 김민준")).isEqualTo(TermRefusal(Reason.HAS_ARROW, "김민중 → 김민준"))
        assertThat(save("김민준", "김민중->김민준")).isEqualTo(TermRefusal(Reason.HAS_ARROW, "김민중->김민준"))
        assertThat(save("가".repeat(40))).isNull() // 한글 40자가 120바이트다.
        assertThat(save("가".repeat(41))).isEqualTo(TermRefusal(Reason.TOO_LONG, "가".repeat(41)))
        assertThat(save("Figma", *Array(9) { "피그마$it" })).isEqualTo(TermRefusal(Reason.TOO_MANY_READINGS, "Figma"))
        assertThat(save("Figma", *Array(8) { "피그마$it" })).isNull()
        assertThat(save("Figma", "픽마")).isEqualTo(TermRefusal(Reason.TOO_MANY_READINGS, "Figma")) // 합치면 아홉이다.
        assertThat(terms().map { it.text to it.heard.size }).containsExactly("Figma" to 8, "가".repeat(40) to 0)
    }

    @Test
    fun `천 개를 넘기지 않고, 넘친 것은 넣지 못했다고 알린다`() = runTest {
        val many = List(1_002) { PortableTerm("단어$it", listOf("다너$it"), null) }
        val result = dictionary.import(many, now = 0)
        assertThat(result).isEqualTo(ImportResult(1_000, listOf(TermRefusal(Reason.FULL, "단어1000"), TermRefusal(Reason.FULL, "단어1001"))))
        assertThat(save("하나 더")).isEqualTo(TermRefusal(Reason.FULL, "하나 더"))
        assertThat(save("단어3", "단어 삼")).isNull() // 있던 단어는 고칠 수 있다.
        assertThat(terms()).hasSize(1_000)
    }

    @Test
    fun `가득 찼으면 발음이 넘치는 단어도 넣었다고 세지 않는다`() = runTest {
        dictionary.import(List(1_000) { PortableTerm("단어$it", emptyList(), null) }, now = 0)
        val result = dictionary.import(listOf(PortableTerm("Figma", List(9) { "피그마$it" }, null), PortableTerm("단어0", listOf("다너"), null)), now = 0)
        assertThat(result).isEqualTo(ImportResult(1, listOf(TermRefusal(Reason.FULL, "Figma"))))
        assertThat(terms().single { it.heard.isNotEmpty() }.text).isEqualTo("단어0")
    }

    @Test
    fun `가득 차 거절된 단어의 폴더는 만들지 않고, 있던 폴더와 단어는 그대로 쓴다`() = runTest {
        recordings.createFolder("있던 폴더", now = 0)
        dictionary.import(List(999) { PortableTerm("단어$it", emptyList(), "있던 폴더") }, now = 0)
        val result = dictionary.import(
            listOf(
                PortableTerm("마지막", emptyList(), "새 폴더"), PortableTerm("넘친 것", emptyList(), "빈 폴더"),
                PortableTerm("넘친 것", emptyList(), "있던 폴더"), PortableTerm("단어0", listOf("다너"), " 있던 폴더 "),
            ),
            now = 0,
        )
        assertThat(result).isEqualTo(ImportResult(2, List(2) { TermRefusal(Reason.FULL, "넘친 것") }))
        assertThat(recordings.observeFolders().first().map { it.name }).containsExactly("있던 폴더", "새 폴더")
        assertThat(terms().single { it.heard.isNotEmpty() }.text).isEqualTo("단어0")
    }

    @Test
    fun `가져올 때는 받지 않는 발음만 빼고 단어는 넣는다`() = runTest {
        val result = dictionary.import(
            listOf(
                PortableTerm("Figma", listOf("피그마", "!") + List(9) { "피그마$it" }, null),
                PortableTerm("?", listOf("물음표"), "안 만들 폴더"),
                PortableTerm("RAG", emptyList(), " "),
            ),
            now = 0,
        )
        assertThat(result.saved).isEqualTo(2)
        assertThat(result.refusals).containsExactly(
            TermRefusal(Reason.TOO_SHORT, "!"), TermRefusal(Reason.TOO_SHORT, "?"),
            TermRefusal(Reason.TOO_MANY_READINGS, "피그마7"), TermRefusal(Reason.TOO_MANY_READINGS, "피그마8"),
        )
        assertThat(terms().map { it.text to it.heard.size }).containsExactly("Figma" to 8, "RAG" to 0)
        assertThat(recordings.observeFolders().first()).isEmpty()
    }

    @Test
    fun `풀어쓴 한글과 안 보이는 글자가 섞여 와도 완성형 하나로 적는다`() = runTest {
        val decomposed = Normalizer.normalize("말결", Normalizer.Form.NFD)
        assertThat(decomposed).isNotEqualTo("말결")
        save("$decomposed\u200B", "\uFEFF$decomposed 앱\u0007", "말결  앱")
        assertThat(terms().single().run { text to heard }).isEqualTo("말결" to listOf("말결 앱"))
    }

    @Test
    fun `엔진에는 녹음의 폴더에 맞는 단어만, 같은 단어는 하나로 준다`() = runTest {
        val work = recordings.createFolder("회사", now = 0)
        val home = recordings.createFolder("집", now = 0)
        for ((id, folderId) in listOf("회의" to work, "메모" to null)) recordings.begin(NewRecording(id, id, 0, folderId, 48_000, 1))
        save("RAG", "래그")
        save("RAG", "랙", folderId = work)
        save("Figma", folderId = home)
        assertThat(dictionary.listedFor("회의")).containsExactly(ListedWord("RAG", listOf("랙", "래그")))
        assertThat(dictionary.listedFor("메모")).containsExactly(ListedWord("RAG", listOf("래그")))

        assertThat(dictionary.observeUnlisted().first()).isEmpty()

        // 한도가 없던 때에 넣은 것. 단어장에는 남고 엔진에는 받는 것만 준다.
        val dao = database.dictionary()
        dao.insertAliases(List(10) { DictionaryAliasEntity(dao.insert(DictionaryTermEntity(text = "옛말", folderId = null)), "예말$it") })
        dao.insert(DictionaryTermEntity(text = "ㅋ", folderId = null))
        dao.insert(DictionaryTermEntity(text = "김민중 → 김민준", folderId = null))
        assertThat(terms().map { it.text }).containsAtLeast("옛말", "ㅋ")
        assertThat(dictionary.listedFor("메모").map { it.text }.toSet()).containsExactly("RAG", "옛말")
        assertThat(dictionary.observeUnlisted().first().values)
            .containsExactly(TermRefusal(Reason.TOO_SHORT, "ㅋ"), TermRefusal(Reason.HAS_ARROW, "김민중 → 김민준"))
    }

    @Test
    fun `같은 소리를 두 곳에 정했으면 엔진에는 폴더의 것만 준다`() = runTest {
        val work = recordings.createFolder("회사", now = 0)
        recordings.begin(NewRecording("회의", "회의", 0, work, 48_000, 1))
        save("Cloud Code", "클로드 코드", "클라우드 코드")
        save("Claude Code", "클로드코드", folderId = work)
        save("피그마")
        save("Figma", "피그마", folderId = work)
        assertThat(dictionary.listedFor("회의")).containsExactly(
            ListedWord("Claude Code", listOf("클로드코드")), ListedWord("Figma", listOf("피그마")), ListedWord("Cloud Code", listOf("클라우드 코드")),
        )
    }

    @Test
    fun `폴더에 정한 규칙은 그 폴더에만 쓰이고 폴더를 지워도 단어는 남는다`() = runTest {
        val work = recordings.createFolder("회사", now = 0)
        dictionary.save(Term(0, "Rack", listOf("랙"), null))
        dictionary.save(Term(0, "RAG", listOf("랙"), work))
        assertThat(terms().rulesFor(null)).containsExactly(TermRule("랙", "Rack"))
        assertThat(terms().rulesFor(work)).containsExactly(TermRule("랙", "RAG"), TermRule("랙", "Rack")).inOrder()
        recordings.deleteFolder(work)
        assertThat(terms().map { it.folderId }).containsExactly(null, null)
    }

    @Test
    fun `고친 짝은 새 단어로, 바른 말이 있으면 그 단어에 더할 꼴로 내놓고 적지는 않는다`() = runTest {
        val work = recordings.createFolder("회사", now = 0)
        val fix = TermRule("유남국장", "윤아 그룹장")
        assertThat(dictionary.draftOf(listOf(fix), work)).isEqualTo(Term(0, "윤아 그룹장", listOf("유남국장"), null))
        assertThat(terms()).isEmpty()

        save("윤아 그룹장", "유나 그룹장")
        val listed = terms().single()
        assertThat(dictionary.draftOf(listOf(fix), work)).isEqualTo(listed.copy(heard = listOf("유남국장", "유나 그룹장")))
        // 띄어쓰기만 다르게 고쳤어도 단어장에 적어 둔 꼴을 따른다.
        assertThat(dictionary.draftOf(listOf(TermRule("유남국장", "윤아그룹장")), null)?.text).isEqualTo("윤아 그룹장")

        // 이 폴더에만 정해 둔 단어가 먼저다. 다른 폴더의 단어는 보지 않는다.
        save("윤아 그룹장", folderId = work)
        assertThat(dictionary.draftOf(listOf(fix), work)?.folderId).isEqualTo(work)
        assertThat(dictionary.draftOf(listOf(fix), null)?.id).isEqualTo(listed.id)
    }

    @Test
    fun `잘못 적힌 말이 이미 단어장에 있거나 단어로 받지 않는 짝은 건너뛴다`() = runTest {
        save("윤아 그룹장", "유남국장")
        val known = listOf(
            TermRule("유남국장", "윤아 그룹장"), TermRule("유남 국장", "윤아 그룹장"),
            TermRule("유남국장", "윤하 국장"), // 다른 말로 정해 두었다.
            // 단어장이 적은 말의 전부나 일부를 그 자리에서만 고쳤다.
            TermRule("윤아 그룹장", "윤하 그룹장"), TermRule("윤아", "윤하"), TermRule("그룹장", "본부장"),
            TermRule("ㅋ", "크크"), TermRule("크크", "가".repeat(41)),
        )
        for (fix in known) assertThat(dictionary.draftOf(listOf(fix), null)).isNull()
        assertThat(dictionary.draftOf(known + TermRule("피그마", "Figma") + TermRule("랙", "RAG"), null)).isEqualTo(Term(0, "Figma", listOf("피그마"), null))
        assertThat(dictionary.draftOf(emptyList(), null)).isNull()
        // 발음이 다 찬 단어에는 더 넣지 못한다.
        save("QRMT", *Array(8) { "큐알엠티$it" })
        assertThat(dictionary.draftOf(listOf(TermRule("큐알엠에스", "QRMT")), null)).isNull()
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
        assertThat(DictionaryFormat.readAny("Figma,피그마\nFigma,픽마\n\nRAG,랙,회사")).containsExactly(
            PortableTerm("Figma", listOf("피그마", "픽마"), null), PortableTerm("RAG", listOf("랙"), "회사"),
        ).inOrder()
        val figma = listOf(PortableTerm("Figma", listOf("피그마"), null))
        assertThat(DictionaryFormat.readAny("적힌 말,바른 말,폴더\n피그마,Figma,")).isEqualTo(figma) // 「용어 사전」 이던 때의 파일
        assertThat(DictionaryFormat.readAny("폴더,발음,단어\n,피그마,Figma")).isEqualTo(figma) // 칸의 차례는 제목이 정한다.
        assertThat(DictionaryFormat.readAny("단어,발음\nFigma,피그마")).isEqualTo(figma)
        for (broken in listOf("한 칸뿐", "가,나,다,라", "\"닫지 않음,나", "{\"terms\": 3}", "{\"terms\":[{\"heard\":[]}]}", ",피그마")) {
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
