package app.malgyeol.e2e

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import java.net.URL
import java.util.regex.Pattern
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 시험 서버(`scripts/models/test_server.py`)에서 진짜 화자 분리 모델을 받아 본다. online debug 앱에서만 돈다.
 *
 * `scripts/android/verify_device.sh --models` 가 서버를 켜고 기기와 잇는다.
 */
@RunWith(AndroidJUnit4::class)
class ModelInstallTest {
    private val app = MalgyeolRobot()
    private val model = "Nemotron 3 Diarization"

    @Before
    fun setUp() {
        server("control")
        app.clearTestData()
        app.grantPermissions()
        app.writeAppFile("files/model_origin", SERVER)
        openModels()
    }

    @After
    fun tearDown() {
        server("control")
        app.forceStop()
        app.clearTestData()
    }

    private fun server(path: String): String = URL(SERVER + path).readText()

    /** 서버가 받은 요청의 시작 자리. */
    private fun requestStarts(): List<Long> = server("requests").lines().filter(String::isNotBlank).map { it.split(' ')[1].toLong() }

    private fun sentBytes(): Long = server("requests").lines().filter(String::isNotBlank).sumOf { it.split(' ')[2].toLong() }

    private fun openModels() {
        app.launch()
        app.tapDescription("설정")
        app.tapText("모델 관리")
        app.scrollToText("누가 말했는지 가르는 모델")
        app.scrollToText(model)
    }

    private fun waitForServer(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + SERVER_TIMEOUT_MILLIS
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "$what: 기다려도 되지 않았다\n${server("requests")}" }
            Thread.sleep(200)
        }
    }

    @Test
    fun 받는_동안_앱이_죽어도_시스템이_되살려_이어_받는다() {
        server("control?rate=8")
        app.tapInRow(model, "내려받기")
        waitForServer("60MB 받기") { sentBytes() > 60_000_000 }
        val before = requestStarts().size
        app.killProcess()
        // 앱을 다시 열지 않는다. 시스템이 작업을 다시 띄워야 한다.
        waitForServer("다시 청하기") { requestStarts().size > before }
        assertThat(app.isInForeground()).isFalse()
        server("control")
        openModels()
        app.see(app.installedText)
        // 처음부터 다시 받지 않았다. 조립법이 머리와 꼬리를 먼저 읽으므로 앞자리 요청은 처음 한 번뿐이다.
        assertThat(requestStarts().filter { it < 8_000_000 }).isEmpty()
    }

    @Test
    fun 끊기고_비트가_뒤집혀도_설치를_마친다() {
        server("control?drop=3&flip=90")
        app.tapInRow(model, "내려받기")
        app.see(app.installedText)
        app.tapInRow(model, "파일 확인")
        app.see(app.installedText)
    }

    @Test
    fun 크기가_다른_파일은_받지_않고_까닭을_보인다() {
        server("control?resize=1")
        app.tapInRow(model, "내려받기")
        app.see(app.textStartingWith("서버의 파일이 이 앱이 아는 모델과 달라서"))
        assertThat(requestStarts()).hasSize(1)
    }

    @Test
    fun 멈추고_이어받고_지운다() {
        server("control?rate=8")
        app.tapInRow(model, "내려받기")
        waitForServer("20MB 받기") { sentBytes() > 20_000_000 }
        app.tapInRow(model, "멈추기")
        app.see(app.textStartingWith(Pattern.compile("\\d+ MB / 199 MB에서 멈췄어요")))
        server("control")
        app.tapInRow(model, "이어받기")
        app.see(app.installedText)
        app.tapInRow(model, "모델 삭제")
        app.seeText("모델을 삭제할까요?")
        app.tapDialogButton("모델 삭제")
        app.see(app.textStartingWith("199 MB · 설치 안 됨"))
        assertThat(app.appFiles("files/models")).doesNotContain(".gguf")
    }

    @Test
    fun 공간이_모자라면_청하기_전에_알린다() {
        app.fillStorage(leaveBytes = 600_000_000)
        try {
            app.tapInRow(model, "내려받기")
            app.see(app.textStartingWith("저장공간이 "))
            assertThat(requestStarts()).isEmpty()
        } finally {
            app.freeStorage()
        }
    }

    private companion object {
        const val SERVER = "http://127.0.0.1:8099/"
        const val SERVER_TIMEOUT_MILLIS = 120_000L
    }
}
