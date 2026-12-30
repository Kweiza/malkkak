package app.malgyeol.e2e

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 설치된 앱을 밖에서 눌러 가며 확인한다. 앱과 프로세스가 달라 앱을 죽여도 시험은 산다. */
@RunWith(AndroidJUnit4::class)
class RecordingFlowTest {
    private val app = MalgyeolRobot()

    @Before
    fun setUp() {
        app.prepare()
        app.launch()
    }

    @After
    fun tearDown() = app.forceStop()

    @Test
    fun 강제_종료된_녹음이_되살아나고_재생된다() {
        app.startRecording()
        app.waitForClock(atLeastSeconds = 5)
        app.tapDescription("북마크")
        val before = app.clockSeconds()
        app.forceStop()

        app.launch()
        app.seeText("녹음을 되살렸어요")
        app.tapText("확인")
        app.tap(By.textContains("되살린 녹음"))

        // 되살린 길이는 죽기 직전에 본 시계보다 짧지 않아야 한다.
        assertThat(app.savedSeconds()).isAtLeast(before)
        app.seeText("북마크")
        app.seeText("아직 전사하지 않았어요")

        app.tapDescription("재생")
        app.see(By.desc("일시정지"))
        app.waitForClock(atLeastSeconds = 2)
    }

    @Test
    fun 화면을_끄고_다른_앱으로_가도_녹음이_이어진다() {
        app.startRecording()
        val startedAt = System.currentTimeMillis()
        app.device.pressHome()
        app.device.sleep()
        Thread.sleep(8_000)
        app.device.wakeUp()
        app.shell("wm dismiss-keyguard")
        app.launch()
        app.seeText("녹음 중")
        val passed = (System.currentTimeMillis() - startedAt) / 1000
        app.tapDescription("끝내기")
        // 화면의 시계가 아니라 파일에 담긴 길이를 실제로 흐른 시간과 견준다.
        val saved = app.savedSeconds()
        val expected = (passed - 1).toInt()
        // 바쁜 컴퓨터의 에뮬레이터는 표본을 실제 시간보다 적게 준다. 그때는 모자란 만큼을 숨기지 않아야 한다.
        if (app.isEmulator && saved < expected) app.seeText("비어 있는 곳") else assertThat(saved).isAtLeast(expected)
    }

    @Test
    fun 알림에서_멈추고_잇고_끝낼_수_있다() {
        app.startRecording()
        app.waitForClock(atLeastSeconds = 1)
        app.device.pressHome()
        app.device.openNotification()
        app.tapText("일시정지")
        app.tapText("이어서 녹음")
        // 멈춘 동안의 머리말도 「일시정지」다. 단추가 바뀐 것은 「이어서 녹음」이 사라진 것으로 안다.
        app.gone(By.text("이어서 녹음"))
        app.tapText("끝내기")
        app.device.pressBack()

        app.launch()
        app.seeText("아직 전사하지 않았어요")
        app.seeText("비어 있는 곳")
    }

    @Test
    fun 메모와_북마크가_시간과_함께_남는다() {
        app.startRecording()
        app.waitForClock(atLeastSeconds = 2)
        app.tapText("메모")
        app.typeText("예산 다시 보기")
        app.tapText("저장")
        app.seeText("예산 다시 보기")
        app.tapDescription("끝내기")
        app.seeText("북마크와 메모")
        app.seeText("예산 다시 보기")
    }

    @Test
    fun 적지_못한_메모는_창에_남아_다시_저장할_수_있다() {
        app.forceStop()
        app.sql(listOf(refusing("INSERT", "markers", "NEW.text = '적지 못할 메모'")))
        app.launch()
        app.startRecording()
        app.waitForClock(atLeastSeconds = 1)
        app.tapText("메모")
        app.typeText("적지 못할 메모")
        app.tapText("저장")
        app.acknowledgeNotSaved()
        app.seeText("적지 못할 메모")
        app.typeText("예산 다시 보기")
        app.tapText("저장")
        app.gone(By.text("저장"))
        app.seeText("예산 다시 보기")
        app.tapDescription("끝내기")
        app.seeText("북마크와 메모")
        app.seeText("예산 다시 보기")
        app.forceStop()
        assertThat(app.sql(listOf("SELECT text FROM markers"))).isEqualTo("예산 다시 보기")
    }

    @Test
    fun 쓰던_메모는_저장하기_전에_녹음이_끝나도_남는다() {
        app.startRecording()
        app.waitForClock(atLeastSeconds = 1)
        app.tapText("메모")
        app.typeText("쓰다 만 생각")
        app.device.pressHome()
        app.device.openNotification()
        app.tapText("끝내기")
        app.device.pressBack()

        app.launch()
        app.seeText("북마크와 메모")
        app.seeText("쓰다 만 생각")
    }

    @Test
    fun 쓰던_메모는_최근_앱에서_쓸어내도_다시_열면_이어서_쓴다() {
        app.startRecording()
        app.waitForClock(atLeastSeconds = 1)
        app.tapText("메모")
        app.typeText("쓰다 만 생각")
        app.swipeAway()

        app.launch()
        app.tapText("녹음 중")
        app.seeText("쓰다 만 생각")
        app.tapText("저장")
        app.gone(By.text("저장"))
        app.tapDescription("끝내기")
        app.seeText("북마크와 메모")
        app.seeText("쓰다 만 생각")
    }

    /** 메모 하나를 끝내 적지 못한 채 알림에서 녹음을 끝내고 앱으로 돌아온다. [seeds] 는 그 전에 DB 에 넣어 둔다. */
    private fun endWithUnsavedMemo(vararg seeds: String) {
        app.forceStop()
        app.sql(seeds.toList() + refusing("INSERT", "markers", "NEW.text = '적지 못할 메모'"))
        app.launch()
        app.startRecording()
        app.waitForClock(atLeastSeconds = 1)
        app.tapText("메모")
        app.typeText("적지 못할 메모")
        app.device.pressHome()
        app.device.openNotification()
        app.tapText("끝내기")
        app.device.pressBack()

        app.launch()
        app.acknowledgeNotSaved()
        app.seeText("적지 못할 메모")
    }

    private fun saveInstead() {
        app.typeText("예산 다시 보기")
        app.tapText("저장")
        app.gone(By.text("저장"))
        app.forceStop()
        assertThat(app.sql(listOf("SELECT text FROM markers"))).isEqualTo("예산 다시 보기")
    }

    @Test
    fun 적지_못한_채_녹음이_끝나도_쓰던_메모를_다시_저장할_수_있다() {
        endWithUnsavedMemo()
        // 실수로 내려도 버리기 전에 묻는다.
        app.closeSheet("저장")
        app.seeText("메모를 아직 저장하지 못했어요")
        app.tapText("취소")
        app.seeText("적지 못할 메모")
        saveInstead()
    }

    @Test
    fun 적지_못한_메모를_두고_휴지통에_다녀올_수_있다() {
        endWithUnsavedMemo(app.seedAudio("old", "지운 녹음", seconds = 1), "UPDATE recordings SET trashed_at = 0 WHERE id = 'old'")
        app.closeSheet("저장")
        app.tapText("휴지통 열기")
        app.seeText("지운 녹음")
        app.rotated { app.staysAway(By.text("적지 못할 메모")) }
        app.tapDescription("뒤로")
        app.seeText("적지 못할 메모")
        saveInstead()
    }

    @Test
    fun 메모와_이름을_적는_동안에는_더_친_글자가_들어가지_않는다() {
        app.startRecording()
        app.waitForClock(atLeastSeconds = 1)
        app.tapText("메모")
        app.typeText("예산 다시 보기")
        app.saveWhileTyping()
        app.tapDescription("끝내기")
        app.seeText("북마크와 메모")
        app.seeText("예산 다시 보기")

        app.tapDescription("더 보기")
        app.tapText("이름 바꾸기")
        app.typeText("주간 회의")
        app.saveWhileTyping()
        app.seeText("주간 회의")
    }

    @Test
    fun 소리가_들어오지_않아도_메모를_적었으면_녹음이_남는다() = app.recordWithoutSound {
        app.tapText("메모")
        app.typeText("다시 전화하기로")
        app.tapText("저장")
        app.seeText("다시 전화하기로")
        app.tapDescription("끝내기")
        assertThat(app.savedSeconds()).isEqualTo(0)
        app.seeText("다시 전화하기로")
        // 들을 소리도 옮길 말도 없다. 메모를 눌러 들으라고도, 전사하라고도 하지 않는다.
        app.staysAway(By.clickable(true).hasDescendant(By.text("다시 전화하기로")))
        app.staysAway(By.text("아직 전사하지 않았어요"))
        app.tapDescription("뒤로")
        app.see(By.textContains("소리 없음"))
    }

    @Test
    fun 폴더_즐겨찾기_제목_찾기가_이어진다() {
        app.startRecording()
        app.waitForClock(atLeastSeconds = 1)
        app.tapDescription("끝내기")
        app.seeText("아직 전사하지 않았어요")

        app.tapDescription("더 보기")
        app.tapText("이름 바꾸기")
        app.typeText("주간 회의")
        app.tapText("저장")
        app.seeText("주간 회의")
        app.tapDescription("즐겨찾기에 추가")
        app.tapDescription("뒤로")

        app.tapDescription("폴더 관리")
        app.tapText("새 폴더")
        app.typeText("회사")
        app.tapText("저장")
        app.seeText("0개")
        app.closeSheet("새 폴더")

        app.tapDescription("더 보기")
        app.tapText("폴더로 옮기기")
        app.tap(By.text("회사").hasParent(By.checkable(true)))
        app.tap(By.text("회사").pkg(app.packageName))
        app.seeText("주간 회의")
        app.tapText("즐겨찾기")
        app.seeText("주간 회의")

        app.tapDescription("제목과 내용에서 찾기")
        app.typeText("없는 제목")
        app.seeText("여기에 맞는 녹음이 없어요")
        app.typeText("회의")
        app.seeText("주간 회의")
    }

    @Test
    fun 다른_앱이_녹음_화면을_열어도_녹음이_시작되지_않는다() {
        // 마이크 권한이 이미 있으므로 녹음 화면이 열리면 물어보는 창 없이 녹음이 시작될 수 있는 상태다.
        for (isRunning in listOf(true, false)) {
            if (!isRunning) app.forceStop()
            app.openInternalRoute("app.malgyeol.Record")
            Thread.sleep(3_000)
            app.see(By.desc("녹음 시작"))
        }
    }
}
