package app.malgyeol.e2e

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 지운 녹음이 휴지통에 갔다가 그대로 돌아오는지, 날짜가 지나거나 지우다 죽었을 때 파일과 DB 가 함께 없어지는지 본다. */
@RunWith(AndroidJUnit4::class)
class TrashFlowTest {
    private val app = MalgyeolRobot()

    @Before
    fun setUp() {
        check(app.isEmulator) { "DB 를 심는 sqlite3 는 에뮬레이터에만 있다" }
        app.prepare()
    }

    @After
    fun tearDown() {
        app.freeStorage()
        app.forceStop()
    }

    /** 사람이 손댄 것이 고루 든 녹음을 심는다. */
    private fun seed(then: List<String> = emptyList()) = app.seedRecording(TITLE, SECONDS, LINES, then = TOUCHED + then)

    private fun open() {
        app.launch()
        app.see(By.desc("설정"))
    }

    private fun deleteFromHome(title: String) {
        app.seeText(title)
        app.performAccessibilityAction("‘$title’ 메뉴 열기")
        app.tapText("삭제")
    }

    private fun openInTrash(title: String) {
        app.seeText(title)
        app.performAccessibilityAction("‘$title’ 메뉴 열기")
    }

    /** 앱을 끄고 본 DB 와 파일. 휴지통의 시계는 앱을 켤 때마다 가므로 뺀다. */
    private fun everything(): String {
        app.forceStop()
        return app.sql(TABLES.map { "SELECT '$it', * FROM $it" }) + "\n" + files()
    }

    /** 파형은 결과 화면을 열 때 만들어 두는 것이라 뺀다. */
    private fun files(): String =
        app.shell("run-as ${app.packageName} find files/recordings -type f").lines().filterNot { it.endsWith("waveform.bin") }.sorted().joinToString("\n")

    private fun recordings(): String {
        app.forceStop()
        return app.sql(listOf("SELECT group_concat(id, ' ') FROM (SELECT id FROM recordings ORDER BY id)"))
    }

    private fun folders(): List<String> =
        app.shell("run-as ${app.packageName} ls files/recordings").split(Regex("\\s+")).filter { it.isNotEmpty() }

    @Test
    fun 지우면_묻지_않고_휴지통으로_가고_바로_되돌릴_수_있다() {
        seed()
        val before = everything()
        open()
        deleteFromHome(TITLE)
        app.seeText("휴지통으로 옮겼어요")
        app.gone(By.text(TITLE))
        app.tapText("되돌리기")
        app.seeText(TITLE)
        app.gone(By.desc("휴지통"))
        assertThat(everything()).isEqualTo(before)
    }

    @Test
    fun 휴대폰을_돌려도_되돌리기가_남고_다른_화면에_다녀오면_없다() {
        seed()
        open()
        deleteFromHome(TITLE)
        app.seeText("휴지통으로 옮겼어요")
        app.rotated {
            app.tapText("되돌리기")
            app.seeText(TITLE)
        }
        deleteFromHome(TITLE)
        app.seeText("휴지통으로 옮겼어요")
        app.tapDescription("설정")
        app.seeText("모델 관리")
        app.tapDescription("뒤로")
        app.see(By.desc("휴지통"))
        app.staysAway(By.text("휴지통으로 옮겼어요"))
    }

    @Test
    fun 끝맺지_못한_녹음을_되살리면_앱을_다시_켜지_않아도_복구된다() {
        seed(
            then = listOf(
                app.seedAudio("cut", "끊긴 회의", seconds = 3),
                "UPDATE recordings SET state = 'RECORDING', capture_session = '죽은 실행', duration_ms = 0, trashed_at = 0 WHERE id = 'cut'",
            ),
        )
        open()
        app.tapDescription("휴지통")
        openInTrash("끊긴 회의")
        app.tapText("되살리기")
        app.seeText("녹음을 되살렸어요")
        app.tapText("확인")
        app.tapDescription("뒤로")
        app.tapText("끊긴 회의")
        // 심은 파일의 머리가 앱이 쓰는 것보다 짧아 앞의 몇 표본이 빠진다.
        assertThat(app.savedSeconds()).isAtLeast(2)
    }

    @Test
    fun 저장공간이_하나도_없어도_앱이_떠서_휴지통을_비울_수_있다() {
        seed(then = listOf(app.seedAudio("big", "큰 것", seconds = 60), "UPDATE recordings SET trashed_at = 0 WHERE id = 'big'"))
        // 넉넉할 때 한 번 열어 자리를 잡아 둔다. 앱을 끄고 DB 를 밖에서 열었다 닫으면 새로 만들어야 할 파일이 없어진다.
        open()
        app.tapDescription("휴지통")
        app.seeText("큰 것")
        recordings()
        assertThat(app.appFiles("databases")).doesNotContain("-wal")
        app.fillStorageFully()
        open()
        app.tapDescription("휴지통")
        app.seeText("큰 것")
        app.tapText("비우기")
        app.seeText("휴지통을 비울까요?")
        app.tapDialogButton("비우기")
        app.see(By.textStartsWith("휴지통이 비어 있어요"))
        app.freeStorage()
        assertThat(recordings()).isEqualTo(RECORDING)
        assertThat(folders()).containsExactly(RECORDING)
    }

    @Test
    fun 듣다가_지우면_소리가_멈추고_휴지통에서_되살리면_모두_그대로다() {
        seed()
        val before = everything()
        open()
        app.tapText(TITLE)
        app.tapDescription("재생")
        app.see(By.desc("일시정지"))
        assertThat(playing()).isTrue()
        app.performAccessibilityAction("‘$TITLE’ 메뉴 열기")
        app.tapText("삭제")

        // 결과 화면은 닫히고 홈이 알린다. 찾기와 폴더에도 없다.
        app.seeText("휴지통으로 옮겼어요")
        app.seeText("0개")
        assertThat(playing()).isFalse()
        app.tapDescription("제목과 내용에서 찾기")
        app.typeText("고친")
        app.seeText("제목에도 내용에도 없는 말이에요")
        app.tapDescription("찾기 닫기")

        app.tapDescription("휴지통")
        app.see(By.textContains("30일\u00A0남음"))
        openInTrash(TITLE)
        app.tapText("되살리기")
        app.seeText("되살렸어요")
        app.see(By.textStartsWith("휴지통이 비어 있어요"))
        app.tapDescription("뒤로")
        app.tapText(TITLE)
        app.seeText("고친 줄")
        app.see(By.textContains("김 부장"))
        assertThat(everything()).isEqualTo(before)
    }

    @Test
    fun 녹음하는_중에_지우면_녹음이_끝나고_되살리면_그때까지의_소리가_있다() {
        app.launch()
        app.startRecording()
        app.waitForClock(atLeastSeconds = 3)
        val heard = app.clockSeconds()
        app.tapDescription("뒤로")
        app.see(By.textContains("녹음 중"))
        app.tapDescription("더 보기")
        app.tapText("녹음을 끝내고 삭제")
        app.seeText("휴지통으로 옮겼어요")
        app.gone(By.textContains("녹음 중"))

        app.tapDescription("휴지통")
        app.tap(By.textEndsWith(" 녹음"))
        app.tapText("되살리기")
        app.seeText("되살렸어요")
        app.tapDescription("뒤로")
        app.tap(By.textEndsWith(" 녹음"))
        assertThat(app.savedSeconds()).isAtLeast(heard)
    }

    @Test
    fun 완전히_지우기와_비우기는_묻고_나서_파일까지_지운다() {
        seed(then = mapOf("a" to "하나", "b" to "둘", "c" to "셋").map { (id, title) -> app.seedAudio(id, title, seconds = 1) } + "UPDATE recordings SET trashed_at = 0 WHERE id != '$RECORDING'")
        open()
        app.tapDescription("설정")
        app.scrollToText("저장공간")
        app.tapText("저장공간")
        app.scrollToText("휴지통")
        app.see(By.textStartsWith("3개 · 삭제하고"))
        app.tapText("휴지통")
        openInTrash("둘")
        app.tapText("완전히 지우기")
        app.seeText("완전히 지울까요?")
        app.tapText("취소")
        openInTrash("둘")
        app.tapText("완전히 지우기")
        app.seeText("완전히 지울까요?")
        app.tapText("완전히 지우기")
        app.gone(By.text("둘"))
        app.see(By.textStartsWith("2개 · "))
        assertThat(folders()).containsExactly(RECORDING, "a", "c")

        app.tapText("비우기")
        app.seeText("휴지통을 비울까요?")
        app.tapDialogButton("비우기")
        app.see(By.textStartsWith("휴지통이 비어 있어요"))
        assertThat(recordings()).isEqualTo(RECORDING)
        assertThat(folders()).containsExactly(RECORDING)
    }

    @Test
    fun 서른_날이_지난_것만_앱을_열_때_지워진다() {
        val day = 86_400_000L
        val boot = app.shell("settings get global boot_count")
        // 넣은 뒤로 며칠이 흘렀는지는 휴지통의 시계로 센다.
        val clock = "INSERT INTO trash_clock VALUES (0, ${40 * day}, $boot, ${SystemClock.elapsedRealtime()}, NULL)"
        seed(
            then = listOf(
                clock, app.seedAudio("old", "오래된 것", seconds = 1), app.seedAudio("young", "남은 것", seconds = 1),
                "UPDATE recordings SET trashed_at = ${10 * day} WHERE id = 'old'",
                "UPDATE recordings SET trashed_at = ${11 * day} WHERE id = 'young'",
            ),
        )
        open()
        app.tapDescription("휴지통")
        app.see(By.textContains("1일\u00A0남음"))
        app.seeText("남은 것")
        app.gone(By.text("오래된 것"))
        assertThat(recordings()).isEqualTo("$RECORDING young")
        assertThat(folders()).containsExactly(RECORDING, "young")
    }

    @Test
    fun 비우다가_죽었으면_다음에_열_때_마저_지운다() {
        val stopped = listOf("marked", "renamed", "bare")
        val rows = stopped.map { app.seedAudio(it, it, seconds = 1) }
        app.seedAudio("orphan", "orphan", seconds = 1)
        seed(then = rows + "UPDATE recordings SET trashed_at = 0, state = 'DELETED' WHERE id != '$RECORDING'")
        // 이름까지 바꾼 것, 파일까지 지운 것, 행까지 지운 것.
        app.shell("run-as ${app.packageName} mv files/recordings/renamed files/recordings/renamed.deleted")
        app.shell("run-as ${app.packageName} rm -r files/recordings/bare")
        app.shell("run-as ${app.packageName} mv files/recordings/orphan files/recordings/orphan.deleted")
        open()
        app.seeText(TITLE)
        app.seeText("1개")
        app.gone(By.desc("휴지통"))
        assertThat(recordings()).isEqualTo(RECORDING)
        assertThat(folders()).containsExactly(RECORDING)
    }

    /** 미디어 세션이 재생 중이라고 말하는가. */
    private fun playing(): Boolean {
        SystemClock.sleep(1_000)
        return app.shell("dumpsys media_session").contains("state=PLAYING")
    }

    private companion object {
        const val TITLE = "지울 회의"
        const val SECONDS = 60
        val LINES = listOf(
            Spoken(0, 1000 to "오늘", 1500 to "시작합니다"),
            Spoken(1, 10_000 to "다음", 10_500 to "주입니다"),
        )

        val TOUCHED = listOf(
            "INSERT INTO folders VALUES (1, '회사', 1)",
            "UPDATE recordings SET folder_id = 1, is_favorite = 1",
            "INSERT INTO markers VALUES (1, 'seeded', 1000, 'MEMO', '적어 둔 것', 1), (2, 'seeded', 2000, 'BOOKMARK', NULL, 2)",
            "UPDATE speakers SET name = '김 부장' WHERE id = 1",
            "UPDATE utterances SET edited_text = '고친 줄' WHERE id = 2",
        )

        val TABLES = listOf(
            "recordings", "folders", "markers", "processing_runs", "transcript_pieces", "words", "speakers", "word_speakers", "utterances",
        )
    }
}
