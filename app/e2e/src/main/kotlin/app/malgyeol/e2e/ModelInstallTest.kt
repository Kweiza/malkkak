package app.malgyeol.e2e

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import com.google.common.truth.Truth.assertThat
import java.util.regex.Pattern
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 모델 관리에서 진짜 화자 분리 모델을 시험 서버에서 받아 본다. online debug 앱에서만 돈다.
 *
 * `scripts/android/verify_device.sh --models` 가 서버를 켜고 기기와 잇는다.
 */
@RunWith(AndroidJUnit4::class)
class ModelInstallTest {
    private val app = MalgyeolRobot()
    private val server = ModelServer()
    private val model = "Nemotron 3 Diarization"

    @Before
    fun setUp() {
        server.reset()
        app.prepare(models = emptyList())
        app.writeAppFile("files/model_origin", ModelServer.ADDRESS)
        app.launchWithoutModels()
        openModels()
    }

    @After
    fun tearDown() {
        server.reset()
        app.forceStop()
        app.clearTestData()
    }

    private fun openModels() {
        app.tapDescription("설정")
        app.tapText("모델 관리")
        app.scrollToText("누가 말했는지 가르는 모델")
        app.scrollToText(model)
    }

    /** 고른 뒤에는 그 창에서 진행률을 보인다. */
    private fun download() {
        app.tapInRow(model, "내려받기")
        app.tapText("Wi-Fi로 받기")
    }

    private fun downloadAndClose() {
        download()
        app.seeText("모델을 받고 있어요")
        app.tapText("닫기")
        app.gone(By.text("모델을 받고 있어요"))
    }

    @Test
    fun 받는_동안_앱이_죽어도_시스템이_되살려_이어_받는다() {
        server.reset("rate=8")
        download()
        server.awaitBytes(60_000_000)
        val before = server.requests().size
        app.killProcess()
        // 앱을 다시 열지 않는다. 시스템이 작업을 다시 띄워야 한다.
        server.awaitNewRequest(before)
        assertThat(app.isInForeground()).isFalse()
        server.reset()
        app.launch()
        // 보던 모델 관리로 돌아온다. 홈으로 나와도, 받는 중이면 안내가 단추를 가리지 않는다.
        app.scrollToText(model)
        repeat(2) { app.tapDescription("뒤로") }
        openModels()
        app.see(app.installedText)
        // 처음부터 다시 받지 않았다. 조립법이 머리와 꼬리를 먼저 읽으므로 앞자리 요청은 처음 한 번뿐이다.
        assertThat(server.requests().filter { it.start < 8_000_000 }).isEmpty()
    }

    @Test
    fun 끊기고_비트가_뒤집혀도_설치를_마친다() {
        server.reset("drop=3&flip=90")
        download()
        app.see(app.installedText)
        app.tapInRow(model, "파일 확인")
        app.see(app.installedText)
    }

    @Test
    fun 크기가_다른_파일은_받지_않고_까닭을_보인다() {
        server.reset("resize=1")
        download()
        app.see(app.textStartingWith("서버의 파일이 이 앱이 아는 모델과 달라서"))
        assertThat(server.requests()).hasSize(1)
    }

    @Test
    fun 멈추고_이어받고_지운다() {
        server.reset("rate=8")
        downloadAndClose()
        server.awaitBytes(20_000_000)
        app.tapInRow(model, "멈추기")
        app.see(app.textStartingWith(Pattern.compile("\\d+ MB / 199 MB에서 멈췄어요")))
        server.reset()
        app.tapInRow(model, "이어받기")
        app.tapText("Wi-Fi로 받기")
        app.see(app.installedText)
        app.tapInRow(model, "모델 삭제")
        app.seeText("모델을 삭제할까요?")
        app.tapDialogButton("모델 삭제")
        app.see(app.textStartingWith("199 MB · 설치 안 됨"))
        // 지운 모델을 받으라고 스스로 다시 묻지 않는다.
        app.staysAway(By.text("Wi-Fi로 받기"))
        assertThat(app.appFiles("files/models")).doesNotContain(".gguf")
    }

    @Test
    fun 파일로_설치하기는_오른쪽_위_점_세_개_안에_있다() {
        app.staysAway(By.text("파일로 설치"))
        app.staysAway(By.textContains("컴퓨터"))
        app.tapDescription("더 보기")
        app.tapText("파일로 설치")
        app.see(By.pkg(FilesApp(app).pkg))
        app.device.pressBack()
        app.see(By.text(model))
    }
}
