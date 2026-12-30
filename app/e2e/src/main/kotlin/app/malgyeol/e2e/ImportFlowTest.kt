package app.malgyeol.e2e

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import com.google.common.truth.Truth.assertThat
import java.util.regex.Pattern
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 다른 앱의 파일을 가져오는 길. 형식마다 소리가 맞는지는 scripts/android/verify_import.py 가 견준다. */
@RunWith(AndroidJUnit4::class)
class ImportFlowTest {
    private val app = MalgyeolRobot()
    private val shared = SharedFiles(app.packageName)
    private val working = By.text(Pattern.compile("가져오는 중 .*"))
    private val picker = Pattern.compile(".*documentsui")
    private val imported = By.textContains("가져왔어요")

    @Before
    fun setUp() {
        app.prepare()
    }

    @After
    fun tearDown() {
        app.forceStop()
        // 고르다 실패하면 이 화면이 남아 다음 시험을 가린다.
        listOf("com.google.android.documentsui", "com.android.documentsui").forEach { app.shell("am force-stop $it") }
        app.freeStorage()
        shared.remove()
    }

    private fun recordings() = app.appFiles("files/recordings -name audio.wav").lines().filter(String::isNotBlank)

    private fun awaitRecordings(count: Int) {
        // 10분짜리가 한가한 맥에서는 1분, 빌드와 겹치면 3분을 넘긴다.
        val deadline = System.currentTimeMillis() + 420_000
        while (recordings().size < count) {
            check(System.currentTimeMillis() < deadline) { "가져오기가 끝나지 않았다: ${recordings()}" }
            Thread.sleep(500)
        }
    }

    private fun leftovers() = app.appFiles("files/imports -type f").lines().filter { it.endsWith(".wav") || it.endsWith(".m4a") }

    @Test
    fun 여러_파일을_공유하면_모두_녹음이_되고_바로_열린다() {
        shared.share(listOf(shared.add(SharedFiles.SHORT, "가 회의.m4a"), shared.add(SharedFiles.SHORT, "나 회의.m4a")))
        app.seeText("가 회의.m4a")
        app.seeText("나 회의.m4a")
        app.seeText("닫기")
        assertThat(recordings()).hasSize(2)

        app.tapText("나 회의.m4a")
        app.see(By.textContains("가져온 M4A 파일"))
        app.tapDescription("재생")
        app.see(By.desc("일시정지"))
        app.device.pressBack()
        app.tapText("닫기")
        app.seeText("가 회의")
        assertThat(app.device.hasObject(By.text("가 회의.m4a"))).isFalse()
    }

    @Test
    fun 가져온_뒤에_삭제한_것은_결과에서도_사라진다() {
        shared.share(listOf(shared.add(SharedFiles.SHORT, "가 회의.m4a"), shared.add(SharedFiles.SHORT, "나 회의.m4a")))
        app.seeText("닫기")
        app.performAccessibilityAction("‘가 회의’ 메뉴 열기")
        app.tapText("삭제")
        app.gone(By.text("가 회의.m4a"))
        app.seeText("나 회의.m4a")
    }

    @Test
    fun 파일_앱에서_골라_가져온다() {
        shared.add(SharedFiles.SHORT, "고를 파일.m4a")
        app.launch()
        app.tapDescription("휴대폰의 소리와 영상 파일 가져오기")
        app.tap(By.desc(Pattern.compile("Show roots|루트 표시")))
        // 지난번에 본 자리에서 열리므로 뒤에 같은 이름의 제목이 있을 수 있다. 서랍의 것만 이 id 를 쓴다.
        val downloads = By.res("android", "title").text(Pattern.compile("Downloads|다운로드")).pkg(picker)
        app.tap(downloads)
        // 지난번에 본 자리가 여기면 서랍 뒤에 파일이 이미 보인다. 닫히기 전에 누르면 서랍이 먹는다.
        app.gone(downloads)
        app.tap(By.textContains("고를 파일").pkg(picker))
        // 여러 개를 고르는 화면이라 한 번 누르면 바로 돌아오거나 「선택」이 나온다.
        if (!app.device.hasObject(By.pkg(app.packageName))) {
            app.device.findObject(By.text(Pattern.compile("(?i)select|open|선택|열기")))?.click()
        }
        app.see(imported)
        assertThat(recordings()).hasSize(1)
    }

    @Test
    fun 가져오다_앱이_죽으면_치우고_알린다() {
        shared.share(listOf(shared.add(SharedFiles.LONG, "긴 회의.m4a")))
        app.see(working)
        // 화면이 먼저 바뀌고 조금 뒤에 소리 파일이 생긴다. 쓰는 도중에 죽여야 하는 시험이라 생기기를 기다린다.
        val deadline = System.currentTimeMillis() + 30_000
        while (leftovers().isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(100)
        app.forceStop()
        assertThat(leftovers()).isNotEmpty()

        app.launch()
        app.seeText("가져오지 못한 파일이 있어요")
        app.see(By.textContains("긴 회의.m4a"))
        app.tapText("확인")
        app.seeText("아직 녹음이 없어요")
        assertThat(leftovers()).isEmpty()
        assertThat(recordings()).isEmpty()
    }

    @Test
    fun 그만두면_아무것도_남지_않는다() {
        shared.share(listOf(shared.add(SharedFiles.LONG, "긴 회의.m4a"), shared.add(SharedFiles.SHORT, "짧은 회의.m4a")))
        app.see(working)
        app.tapText("모두 취소")
        // 쓰던 파일을 지운 뒤에야 가져오기 칸이 사라진다.
        assertThat(app.device.wait(Until.gone(By.text("모두 취소")), 40_000)).isTrue()
        app.seeText("아직 녹음이 없어요")
        assertThat(leftovers()).isEmpty()
        assertThat(recordings()).isEmpty()
    }

    @Test
    fun 다른_앱으로_가도_끝까지_가져온다() {
        shared.share(listOf(shared.add(SharedFiles.LONG, "긴 회의.m4a")))
        app.see(working)
        app.device.pressHome()
        awaitRecordings(1)
        app.launch()
        app.see(imported)
        app.see(By.text(Pattern.compile("(10분|9분 \\d+초) 가져왔어요.*")))
    }

    @Test
    fun 저장공간이_모자라면_알리고_치운다() {
        val uri = shared.add(SharedFiles.LONG, "긴 회의.m4a")
        // 녹음할 자리로 512MB 를 남기고 8MB 마다 보므로 10분짜리(58MB)는 앞부분에서 멈춘다.
        app.fillStorage(leaveBytes = 524L * 1024 * 1024)
        shared.share(listOf(uri))
        app.on(By.textContains("저장공간이 모자라요"), timeoutMillis = 120_000) {}
        assertThat(leftovers()).isEmpty()
        assertThat(recordings()).isEmpty()
    }

    @Test
    fun 흘려_받다_끊긴_파일은_잘렸다고_말하고_녹음에도_남긴다() {
        StreamingFiles.bytes = shared.read(SharedFiles.SHORT)
        shared.share(listOf(StreamingFiles.uri(StreamingFiles.WHOLE), StreamingFiles.uri(StreamingFiles.CUT)))
        app.see(By.textContains("파일이 깨졌거나 덜 받아져"))
        app.see(imported)
        assertThat(recordings()).hasSize(2)

        app.tapText(StreamingFiles.CUT)
        app.scrollToText("가져온 파일이 깨졌거나 덜 받아져 여기까지만 있어요")
    }

    @Test
    fun 읽을_권한이_없는_파일은_그것만_실패한다() {
        // startActivity 는 공유하는 주소에 읽을 권한을 저절로 붙인다. am 은 붙이지 않아 주소만 건너간다.
        val uri = shared.add(SharedFiles.SHORT, "못 읽는 파일.m4a")
        app.shell("am start -a android.intent.action.SEND -t audio/mp4 --eu android.intent.extra.STREAM $uri -n ${shared.receiver}")
        app.see(By.textContains("읽을 수 없는 파일이에요"))
        assertThat(recordings()).isEmpty()
    }

    @Test
    fun 녹음하는_중에_공유해도_녹음_화면이_그대로다() {
        app.launch()
        app.startRecording()
        app.waitForClock(atLeastSeconds = 2)
        shared.share(listOf(shared.add(SharedFiles.SHORT, "녹음 중에 온 파일.m4a")))
        val before = app.clockSeconds()
        app.seeText("녹음 중")
        app.waitForClock(atLeastSeconds = before + 2)
        assertThat(recordings()).hasSize(1) // 녹음하고 있는 것. 가져오기는 녹음이 끝난 뒤에 한다.
        app.tapDescription("끝내기")
        app.savedSeconds()
        awaitRecordings(2)
    }

    @Test
    fun 녹음하는_중에_흘려_오는_파일은_받아만_두고_녹음이_끝나면_푼다() {
        StreamingFiles.bytes = shared.read(SharedFiles.LONG)
        app.launch()
        app.startRecording()
        app.waitForClock(atLeastSeconds = 2)
        shared.share(listOf(StreamingFiles.uri(StreamingFiles.WHOLE)))
        app.waitForClock(atLeastSeconds = app.clockSeconds() + 8)
        assertThat(leftovers().map { it.substringAfterLast('/') }).containsExactly("original.m4a")
        assertThat(app.appFiles("files/imports -type f -name original.m4a -size ${StreamingFiles.bytes.size}c")).isNotEmpty()
        app.tapDescription("끝내기")
        app.savedSeconds()
        awaitRecordings(2)
        assertThat(leftovers()).isEmpty()
        app.device.pressBack()
        app.see(imported)
    }
}
