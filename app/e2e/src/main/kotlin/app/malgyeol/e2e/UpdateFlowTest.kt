package app.malgyeol.e2e

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 새 버전을 묻고 홈에 알리는 일. online debug 앱에서만 돈다.
 *
 * `scripts/android/verify_device.sh --update` 가 시험 서버를 켜고 기기와 잇는다.
 */
@RunWith(AndroidJUnit4::class)
class UpdateFlowTest {
    private val app = MalgyeolRobot()
    private val server = ModelServer()
    private val anyBanner = By.textEndsWith("버전이 새로 나왔어요")

    @Before
    fun setUp() {
        server.reset("release=v9.0.0")
        app.prepare()
        app.writeAppFile("files/release_origin", ModelServer.LATEST_RELEASE)
    }

    @After
    fun tearDown() {
        server.reset()
        app.forceStop()
        app.clearTestData()
    }

    private fun banner(version: String) = By.text("$version 버전이 새로 나왔어요")

    private fun relaunch() {
        app.forceStop()
        app.launch()
        app.see(By.desc("녹음 시작"))
    }

    private fun openAppInfo() {
        app.tapDescription("설정")
        app.scrollToText("새 버전 확인")
    }

    @Test
    fun 배너를_누르면_서버가_준_주소가_아니라_정해_둔_곳이_열린다() {
        app.launch()
        app.see(banner("9.0.0"))
        assertThat(app.pageOpenedBy { app.tap(banner("9.0.0")) }).isEqualTo("https://github.com/Kweiza/malkkak/releases/latest")

        // 돌아와도 배너는 그대로이고, 하루가 지나지 않았으니 다시 묻지 않는다.
        app.launch()
        app.see(banner("9.0.0"))
        relaunch()
        app.see(banner("9.0.0"))
        assertThat(server.requests()).hasSize(1)
    }

    @Test
    fun 닫으면_다시_켜도_없고_더_새_버전이_나오면_다시_뜬다() {
        app.launch()
        app.see(banner("9.0.0"))
        app.tapDescription("새 버전 소식 닫기")
        app.gone(anyBanner)
        relaunch()
        app.staysAway(anyBanner)

        // 닫았어도 설정에서는 받을 수 있다.
        openAppInfo()
        app.scrollTo(banner("9.0.0"))
        app.device.pressBack()

        server.reset("release=v9.10.0")
        app.forceStop()
        app.makeUpdateCheckDue()
        app.launch()
        app.see(banner("9.10.0"))
    }

    @Test
    fun 서버가_거절해도_조용히_넘어가고_앞서_들은_것은_남는다() {
        server.reset("release=v9.0.0&refuse=403")
        app.launch()
        server.awaitNewRequest(before = 0)
        app.staysAway(anyBanner)
        relaunch()
        app.staysAway(anyBanner)
        assertThat(server.requests()).hasSize(1)

        openAppInfo()
        app.tapText("지금 확인하기")
        app.see(By.textStartsWith("확인하지 못했어요"))
        server.reset("release=v9.0.0")
        app.tapText("지금 확인하기")
        app.seeText("새 버전이 나와 있어요.")
        app.scrollTo(banner("9.0.0"))

        // 다시 물을 때가 되었는데 답을 듣지 못했다.
        server.reset("refuse=503")
        app.forceStop()
        app.makeUpdateCheckDue()
        app.launch()
        server.awaitNewRequest(before = 0)
        app.see(banner("9.0.0"))
    }

    @Test
    fun 끄면_묻지도_알리지도_않는다() {
        app.launch()
        app.see(banner("9.0.0"))
        openAppInfo()
        app.tapText("새 버전 확인")
        app.device.pressBack()
        app.see(By.desc("녹음 시작"))
        app.staysAway(anyBanner)

        server.reset("release=v9.0.0")
        app.forceStop()
        app.makeUpdateCheckDue()
        app.launch()
        app.see(By.desc("녹음 시작"))
        app.staysAway(anyBanner)
        assertThat(server.requests()).isEmpty()

        // 켤 때 묻지 않을 뿐, 손으로는 확인할 수 있다.
        server.reset("release=v0.0.1")
        openAppInfo()
        app.tapText("지금 확인하기")
        app.seeText("지금 쓰는 버전이 가장 새 버전이에요.")
    }

    @Test
    fun 브라우저가_없으면_튕기지_않고_주소를_알린다() {
        app.withoutBrowser {
            app.launch()
            app.tap(banner("9.0.0"))
            app.seeText("인터넷 페이지를 열 앱이 없어요")
            app.see(By.textContains("https://github.com/Kweiza/malkkak/releases/latest"))
            app.tapText("확인")
            app.see(banner("9.0.0"))
        }
    }

    @Test
    fun 녹음_화면에는_뜨지_않는다() {
        app.launch()
        app.see(banner("9.0.0"))
        app.startRecording()
        app.staysAway(anyBanner)
        app.tapDescription("끝내기")
        app.savedSeconds()
    }
}
