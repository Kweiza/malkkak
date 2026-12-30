package app.malgyeol.e2e

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import com.google.common.truth.Truth.assertThat
import java.util.regex.Pattern
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 내보내기 화면에서 고른 것이 고른 자리와 공유 창으로만 나간다. 형식마다의 내용은 core/export 의 기준 출력이 본다. */
@RunWith(AndroidJUnit4::class)
class ExportFlowTest {
    private val app = MalgyeolRobot()
    private val shared = SharedFiles(app.packageName)
    private val saveButton = By.text(Pattern.compile("(?i)save|저장")).pkg(Pattern.compile(".*documentsui"))

    @Before
    fun setUp() {
        app.prepare()
        removeSaved()
        app.shell("run-as ${app.packageName} rm -rf cache/exports")
        shared.share(listOf(shared.add(SharedFiles.SHORT, "$TITLE.m4a")))
        app.see(By.textContains("가져왔어요"))
        app.tapText("닫기")
        // 저장할 자리에 같은 이름이 있으면 파일 앱이 이름을 바꾼다.
        shared.remove()
    }

    @After
    fun tearDown() {
        app.forceStop()
        listOf("com.google.android.documentsui", "com.android.documentsui").forEach { app.shell("am force-stop $it") }
        removeSaved()
        shared.remove()
    }

    /** 파일만 지우면 미디어 목록에 이름이 남아 다음 시험이 같은 이름의 파일을 만들지 못한다. 목록에서 지우면 파일도 함께 지워진다. */
    private fun removeSaved() = listOf("m4a", "srt", "txt").forEach {
        app.shell("content delete --uri content://media/external/file --where _data='/storage/emulated/0/Download/$TITLE.$it'")
    }

    private fun openExport() {
        app.tapDescription("더 보기")
        app.tapText("내보내기")
        app.seeText("내보낼 것")
    }

    private fun temporaryFiles() = app.appFiles("cache/exports -type f").lines().filter { "/exports/" in it }

    /** 가져온 녹음의 DB 를 [statements] 로 고치고 앱을 다시 연다. */
    private fun change(statements: (recording: String) -> List<String>) {
        app.forceStop()
        val recording = app.appFiles("files/recordings -name audio.wav").substringBeforeLast('/').substringAfterLast('/')
        app.sql(statements(recording))
        app.launch()
    }

    /** 엔진을 돌리지 않고, 전사와 화자 분리가 끝난 것과 같은 행을 넣는다. */
    private fun putTranscript(vararg markers: Pair<Int, String?>) = change { recording ->
        transcriptStatements(recording, LINES, names = mapOf(0 to "김 팀장")) + markerStatements(recording, *markers)
    }

    private fun marksSwitch(): BySelector = By.checkable(true).hasDescendant(By.text("북마크와 메모"))

    /** 저장한 글 파일에서 제목과 녹음한 때를 뺀 것. */
    private fun savedText(): String {
        app.tapText("저장")
        app.tap(saveButton)
        app.seeText("저장했어요")
        app.tapText("확인")
        return app.shell("cat $SAVED.txt").lines().drop(3).joinToString("\n")
    }

    @Test
    fun 전사가_없으면_소리만_받은_그대로_저장한다() {
        openExport()
        app.seeText("글과 자막은 끝까지 전사한 글이 있어야 내보낼 수 있어요.")
        assertThat(app.on(By.hasDescendant(By.text("자막 (SRT)")).checkable(true)) { it.isEnabled }).isFalse()
        app.see(By.textContains("가져온 파일 그대로 · M4A"))

        app.tapText("저장")
        app.tap(saveButton)
        app.seeText("저장했어요")
        assertThat(app.shell("cmp $SAVED.m4a ${SharedFiles.SOURCE}/${SharedFiles.SHORT}")).isEmpty()
        app.tapText("확인")
        assertThat(temporaryFiles()).isEmpty()
    }

    @Test
    fun 전사가_있으면_고른_대로_자막을_저장한다() {
        putTranscript()
        openExport()
        app.tapText("자막 (SRT)")
        app.scrollToText("화자 이름")
        app.tapText("화자 이름")
        app.tapText("저장")
        app.tap(saveButton)
        app.seeText("저장했어요")
        assertThat(app.shell("cat $SAVED.srt").replace("\r", "")).isEqualTo(
            """
            1
            00:00:01,000 --> 00:00:02,400
            화자 1: 시험으로 넣은 문장입니다

            2
            00:00:04,000 --> 00:00:05,000
            화자 2 (추정): 네

            3
            00:00:20,000 --> 00:00:27,000
            (전사하지 못한 부분)
            """.trimIndent(),
        )
    }

    @Test
    fun 저장할_자리를_고르는_동안_화면을_돌려도_저장한다() {
        putTranscript()
        openExport()
        app.tapText("글 (TXT)")
        app.tapText("저장")
        app.see(saveButton)
        app.rotated {
            app.tap(saveButton)
            app.seeText("저장했어요")
            app.tapText("확인")
        }
        assertThat(app.shell("cat $SAVED.txt")).contains("시험으로 넣은 문장입니다")
    }

    @Test
    fun 내보낼_것을_읽지_못하면_빈_파일을_남기지_않는다() {
        openExport()
        app.tapText("저장")
        app.see(saveButton)
        val original = app.appFiles("files/recordings -name original.m4a").trim()
        app.shell("run-as ${app.packageName} rm $original")
        app.tap(saveButton)
        app.seeText("내보내지 못했어요")
        assertThat(app.shell("ls /sdcard/Download")).doesNotContain(TITLE)
    }

    @Test
    fun 글을_공유하면_공유_창이_열리고_임시_파일은_하나만_남는다() {
        putTranscript()
        openExport()
        app.tapText("글 (TXT)")
        app.tapText("공유")
        app.see(By.textContains("$TITLE.txt"))
        assertThat(temporaryFiles()).hasSize(1)
        app.device.pressBack()
        app.seeText("내보낼 것")
    }

    @Test
    fun 북마크와_메모는_고를_때만_글에_들어가고_자막에는_들어가지_않는다고_알린다() {
        putTranscript(1500 to "혼자 볼 메모", 4000 to null)
        openExport()
        app.tapText("자막 (SRT)")
        app.scrollTo(By.textStartsWith("북마크와 메모는 자막에 들어가지 않아요"))
        app.staysAway(marksSwitch())

        app.scrollBackTo(By.text("글 (TXT)"))
        app.tapText("글 (TXT)")
        app.scrollToText("북마크와 메모")
        assertThat(app.on(marksSwitch()) { it.isChecked }).isFalse()
        assertThat(savedText()).isEqualTo(
            """
            [00:01] 김 팀장: 시험으로 넣은 문장입니다

            [00:04] 화자 2 (추정): 네

            [00:20] (전사하지 못한 부분)
            """.trimIndent(),
        )

        removeSaved()
        app.tapText("북마크와 메모")
        assertThat(savedText()).isEqualTo(
            """
            [00:01] 김 팀장: 시험으로 넣은 문장입니다

            [00:01] (메모) 혼자 볼 메모

            [00:04] (북마크)

            [00:04] 화자 2 (추정): 네

            [00:20] (전사하지 못한 부분)
            """.trimIndent(),
        )
    }

    @Test
    fun 소리도_전사도_없는_녹음은_북마크와_메모만_글로_내보낸다() {
        change { recording ->
            markerStatements(recording, 0 to "다시 전화하기로") + "UPDATE recordings SET duration_ms = 0 WHERE id = '$recording'"
        }
        openExport()
        app.see(By.textStartsWith("끝까지 전사한 글이 없어서"))
        app.staysAway(By.text("원본 오디오"))
        assertThat(app.on(By.hasDescendant(By.text("자막 (SRT)")).checkable(true)) { it.isEnabled }).isFalse()
        app.scrollToText("북마크와 메모")
        assertThat(app.on(marksSwitch()) { it.isChecked }).isTrue()
        app.staysAway(By.text("시각"))
        assertThat(savedText()).isEqualTo("[00:00] (메모) 다시 전화하기로")
    }

    private companion object {
        /** 셸 명령에 그대로 들어가므로 빈칸이 없어야 한다. */
        const val TITLE = "내보낼회의"
        const val SAVED = "/sdcard/Download/$TITLE"

        val LINES = listOf(
            Spoken(0, 1000 to "시험으로", 1500 to "넣은", 2000 to "문장입니다"),
            Spoken(1, 4000 to "네", isUncertain = true),
            Unheard(20_000, 40_000),
        )
    }
}
