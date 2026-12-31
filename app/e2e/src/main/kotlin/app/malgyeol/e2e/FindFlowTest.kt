package app.malgyeol.e2e

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 전사가 끝난 녹음을 심어 두고, 홈에서 내용을 찾아 그 자리로 가고, 화자 수와 화자 나누기를 본다. */
@RunWith(AndroidJUnit4::class)
class FindFlowTest {
    private val app = MalgyeolRobot()

    @Before
    fun setUp() {
        check(app.isEmulator) { "DB 를 심는 sqlite3 는 에뮬레이터에만 있다" }
        app.prepare()
    }

    @After
    fun tearDown() = app.forceStop()

    private fun open(version: Int = LATEST, then: List<String> = emptyList(), missing: String? = null) {
        app.seedRecording(TITLE, SECONDS, LINES, version, then)
        if (missing == null) app.launch() else {
            app.removeModel(missing)
            app.launchWithoutModels()
        }
        app.seeText(TITLE)
    }

    private fun find(text: String) {
        app.tapDescription(FIND)
        app.typeText(text)
    }

    /** 목록의 둘째 줄은 낱말이 갈라지지 않게 끊기지 않는 빈칸으로 잇는다. */
    private fun speakers(count: Int) = By.textContains("화자\u00A0${count}명")

    @Test
    fun 앱을_켜거나_다른_화면에_다녀와도_목록은_맨_위부터_보인다() {
        // 목록이 화면보다 짧으면 밀려난 칸도 저절로 다시 내려온다.
        val more = List(LONG_LIST) { app.seedAudio("more$it", "다른 녹음 $it", seconds = 1) }
        open(then = more + "UPDATE recordings SET created_at = created_at - 1 WHERE id LIKE 'more%'")
        app.seeText("즐겨찾기")
        app.tapDescription("자주 쓰는 단어")
        app.seeText("단어 넣기")
        app.device.pressBack()
        app.seeText("즐겨찾기")
        app.seeText(TITLE)
    }

    @Test
    fun 글에서_찾다가_줄의_더_보기를_열면_창이_처음_뜬_자리에_머문다() {
        open()
        app.tapText(TITLE)
        app.tapDescription("글에서 찾기")
        app.typeText("다음주")
        // 시트의 자리는 앱이 답해야 알 수 있어, 바쁜 기기에서는 셋에 한 번쯤 내려앉는 것을 놓친다. 세 번 본다.
        repeat(3) { app.opensInPlace("글 고치기") { app.tapDescription("10초 줄 더 보기") } }
    }

    @Test
    fun 홈에서_내용을_찾아_누르면_그_자리로_가고_거기서부터_들린다() {
        // 원문을 따로 적지 않던 버전에서 올라온 녹음이다.
        open(version = 2)
        find("다음주")
        app.seeText(TITLE)
        app.seeText("화자 2")
        app.seeText("00:10")
        app.tapText(EXCERPT)

        // 줄은 10초에 시작하지만 찾은 말은 50초에 있다.
        app.see(By.desc("글에서 찾기"))
        app.seeText(LINES[1].text)
        assertThat(app.playbackSeconds()).isEqualTo(50)
        app.tapDescription("재생")
        app.tapDescription("일시정지")
        app.see(By.desc("재생"))
        assertThat(app.playbackSeconds()).isIn(50..70)

        // 여기서 이어 찾으면 찾던 말에서 시작한다.
        app.tapDescription("글에서 찾기")
        app.see(By.desc("1곳 가운데 1번째"))
        app.tapDescription("찾기 끝내기")

        // 돌아오면 찾은 목록이 그대로 있다.
        app.tapDescription("뒤로")
        app.seeText(EXCERPT)
        app.typeText("없는 말")
        app.seeText("제목에도 내용에도 없는 말이에요")
        app.typeText("심은 회의")
        app.seeText(TITLE)
        app.gone(By.text(EXCERPT))
    }

    @Test
    fun 끝까지_들은_녹음을_찾아_열면_자리만_옮기고_소리는_내지_않는다() {
        open()
        app.tapText(TITLE)
        app.scrollToText(LAST)
        app.tapWord(LAST, "질문")
        app.see(By.desc("일시정지"))
        app.on(By.desc("재생"), LISTEN_TIMEOUT_MILLIS) {}
        assertThat(app.playbackSeconds()).isEqualTo(SECONDS)
        app.tapDescription("뒤로")

        find("다음주")
        app.tapText(EXCERPT)
        app.see(By.desc("글에서 찾기"))
        SystemClock.sleep(1_500) // 저절로 재생되면 자리가 넘어간다.
        app.see(By.desc("재생"))
        assertThat(app.playbackSeconds()).isEqualTo(50)
    }

    @Test
    fun 고친_글로_찾고_많으면_펼쳐_본다() {
        val edited = "대시보드 확인했습니다"
        open(then = listOf("UPDATE utterances SET edited_text = '$edited' WHERE id = 3"))
        find("대시보드")
        app.tapText(edited)
        app.see(By.desc("글에서 찾기"))
        app.tapDescription("뒤로")
        app.typeText("다")
        app.gone(By.text(LAST))
        app.tapText("1줄 더 보기")
        app.scrollToText(LAST)
    }

    @Test
    fun 화자를_합치면_홈의_화자_수도_바뀐다() {
        open()
        app.see(speakers(3))
        app.tapText(TITLE)
        app.tapText("화자 3명")
        app.see(By.textStartsWith("말한 시간은 줄의"))
        app.tapText("화자 3")
        app.tapText("다른 화자와 합치기")
        app.seeText("화자 3의 말을 누구와 합칠까요?")
        app.tapText("화자 2")
        app.seeText("화자 2명")
        app.tapDescription("뒤로")
        app.see(speakers(2))
    }

    @Test
    fun 화자_모델이_없으면_시작하기_전에_고른다() {
        open(then = listOf("DELETE FROM processing_runs"), missing = DIAR_MODEL)
        app.gone(speakers(3))
        app.tapText(TITLE)
        app.seeText("아직 전사하지 않았어요")
        app.gone(By.text("처음부터 다시 전사"))
        app.tapText("전사 시작")
        app.seeText("화자 나누기 모델이 없어요")
        app.visitModelInstall()

        app.tapText("전사 시작")
        app.tapText("화자 없이 전사")
        app.gone(By.text("전사 시작"))
        // 심은 모델은 껍데기라 열지 못한다. 없는 화자 모델을 받자고 묻지 않고, 있는 전사 모델을 살피러 간다.
        app.see(By.textStartsWith("모델 파일을 열지 못했어요"))
        app.tapText("모델 관리")
        app.seeText("말을 글로 옮기는 모델")
        app.forceStop()
        assertThat(app.sql(listOf("SELECT group_concat(stage, ' ') FROM (SELECT stage FROM processing_runs ORDER BY id)"))).isEqualTo("TRANSCRIBE DIARIZE")
    }

    @Test
    fun 화자를_나누지_못한_녹음은_글을_고칠_수_있고_나누다_실패해도_고친_글이_남는다() {
        val skipped = listOf(
            "UPDATE processing_runs SET state = 'SKIPPED' WHERE stage = 'DIARIZE'",
            "UPDATE utterances SET speaker_id = NULL", "UPDATE word_speakers SET speaker_id = NULL", "DELETE FROM speakers",
        )
        open(then = skipped, missing = DIAR_MODEL)
        app.gone(By.textContains("명"))
        app.tapText(TITLE)
        app.seeText("화자는 나누지 못했어요")
        app.seeText("모델 설치")
        app.scrollTo(By.desc("1초 줄 더 보기"))
        app.tapDescription("1초 줄 더 보기")
        app.tapText("글 고치기")
        app.typeText("고친 줄")
        app.tapText("저장")
        app.seeText("고친 줄")

        app.forceStop()
        app.seedModel(DIAR_MODEL)
        app.launch()
        app.tapText(TITLE)
        app.tapText("화자 나누기")
        app.seeText("화자를 나눌까요?")
        app.tapText("지우고 나누기")
        // 증서만 있는 모델이라 열리지 않는다.
        app.seeText("이어서 하기")
        app.scrollToText("고친 줄")
        app.forceStop()
        assertThat(app.sql(listOf("SELECT state FROM processing_runs ORDER BY id DESC LIMIT 1", "SELECT count(*) FROM edits"))).isEqualTo("FAILED\n1")
    }

    private companion object {
        const val TITLE = "심은회의"
        const val SECONDS = 90
        const val LONG_LIST = 15
        const val LISTEN_TIMEOUT_MILLIS = 30_000L
        const val FIND = "제목과 내용에서 찾기"

        val LINES = listOf(
            Spoken(0, 1000 to "오늘", 1500 to "회의를", 2000 to "시작합니다"),
            Spoken(
                1, 10_000 to "저는", 10_500 to "대시보도", 11_000 to "일정을", 11_500 to "말하겠습니다",
                50_000 to "배포는", 50_500 to "다음", 51_000 to "주입니다",
            ),
            Spoken(2, 60_000 to "대시보도", 60_500 to "확인했습니다"),
            Spoken(1, 80_000 to "질문", 80_500 to "없습니다"),
        )

        /** 「다음 주」 앞이 길어 낱말 사이에서 잘렸다. */
        const val EXCERPT = "… 일정을 말하겠습니다 배포는 다음 주입니다"
        val LAST = LINES.last().text
    }
}
