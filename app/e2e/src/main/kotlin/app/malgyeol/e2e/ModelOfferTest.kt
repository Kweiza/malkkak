package app.malgyeol.e2e

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import com.google.common.truth.Truth.assertThat
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 모델이 없을 때의 안내와, 어느 연결로 받을지 고르는 일. online debug 앱에서만 돈다.
 *
 * `scripts/android/verify_device.sh --models` 가 시험 서버를 켜고 기기와 잇는다.
 */
@RunWith(AndroidJUnit4::class)
class ModelOfferTest {
    private val app = MalgyeolRobot()
    private val server = ModelServer()
    private val shared = SharedFiles(app.packageName)
    private val offer = By.text("글로 옮기려면 모델을 받아야 해요")
    private val underWay = By.text("모델을 받고 있어요")
    private val waitingForWifi = By.textContains("Wi-Fi를 기다리고 있어요")

    @Before
    fun setUp() {
        server.reset()
        app.prepare()
        app.writeAppFile("files/model_origin", ModelServer.ADDRESS)
    }

    @After
    fun tearDown() {
        server.reset()
        app.forceStop()
        shared.remove()
        app.clearTestData()
    }

    @Test
    fun 켤_때마다_한_번_안내하고_녹음은_그대로_된다() {
        app.launch()
        app.see(offer)
        for (text in listOf("2.35 GB", "199 MB", "받을 크기", "2.55 GB", "휴대폰에 남은 공간")) app.seeText(text)
        app.see(By.textContains("데이터를 2.55 GB"))
        app.tapText("나중에")
        app.gone(offer)

        // 같은 실행 안에서는 화면이 바뀌어도 다시 묻지 않는다.
        app.tapDescription("설정")
        app.seeText("모델 관리")
        app.device.pressBack()
        app.rotated { app.staysAway(offer) }

        app.startRecording()
        app.waitForClock(atLeastSeconds = 2)
        app.tapDescription("끝내기")
        assertThat(app.savedSeconds()).isAtLeast(1)

        // 전사하려고 할 때도 같은 안내다.
        app.tapText("모델 설치")
        app.see(offer)
        app.tapText("나중에")
        app.gone(offer)

        app.forceStop()
        app.launch()
        app.see(offer)
        assertThat(server.requests()).isEmpty()
    }

    @Test
    fun 고르면_차례로_받고_다시_켜면_안내_대신_홈에서_진행률을_보인다() {
        server.reset("rate=8")
        app.launch()
        app.tapText("Wi-Fi로 받기")
        app.see(underWay)
        app.seeText("다른 모델을 다 받으면 이어서 받아요")
        server.awaitBytes(10_000_000)
        assertThat(server.requests().map { it.file }.distinct()).hasSize(1)
        app.killProcess()

        app.launch()
        app.seeText("모델 받는 중")
        app.staysAway(By.text("Wi-Fi로 받기"))

        app.tapText("받는 방법 바꾸기")
        app.tapText("모바일 데이터로 받기")
        app.seeText("Wi-Fi로 받기")
        app.tapText("닫기")
        app.tapText("멈추기")
        app.seeText("모델을 아직 다 받지 않았어요")

        // 멈춰 둔 채 다시 켜면 다시 안내한다. 받은 만큼은 뺀다.
        app.forceStop()
        app.launch()
        app.see(offer)
        app.see(By.textContains("에서 멈췄어요"))
        assertThat(app.device.hasObject(By.text("2.35 GB"))).isFalse()
    }

    @Test
    fun 모바일_데이터만_있으면_고른_대로_기다리거나_받는다() {
        server.reset("rate=8")
        app.withoutWifi {
            app.launch()
            app.see(app.textStartingWith("지금은 Wi-Fi가 아니에요"))
            app.tapText("Wi-Fi로 받기")
            app.see(waitingForWifi)
            app.seeText("연결되면 모델을 받을게요")
            app.staysAway(By.textContains("GB / 2.35 GB"))
            assertThat(server.requests()).isEmpty()

            app.tapText("모바일 데이터로 받기")
            server.awaitBytes(5_000_000)

            // 받는 중에 되돌리면 바로 멈추고 Wi-Fi 를 기다린다.
            app.tapText("Wi-Fi로 받기")
            app.see(waitingForWifi)
            server.reset("rate=8")
            app.tapText("닫기")
            app.seeText("모델 받기를 기다리는 중")
            app.see(waitingForWifi)
            assertThat(server.requests()).isEmpty()
        }
        server.awaitBytes(5_000_000)
        app.seeText("모델 받는 중")
    }

    @Test
    fun 받다가_Wi_Fi_가_끊기면_기다렸다가_이어_받고_끝나면_안내가_사라진다() {
        app.seedModel(ASR)
        server.reset("rate=8")
        app.launch()
        app.seeText("누가 말했는지 가르려면 모델을 받아야 해요")
        app.tapText("Wi-Fi로 받기")
        server.awaitBytes(30_000_000)
        app.withoutWifi {
            app.see(waitingForWifi)
            server.reset()
        }
        app.gone(underWay)
        app.staysAway(By.text("모델 받는 중"))
        assertThat(server.requests().filter { it.start < 8_000_000 }).isEmpty()
        assertThat(app.appFiles("files/models/diar-bf16")).contains(".gguf")
    }

    @Test
    fun 공간이_모자라면_얼마를_비울지_알리고_비우고_오면_받는다() {
        app.fillStorage(leaveBytes = 600_000_000)
        try {
            app.launch()
            app.see(By.textContains("저장공간이 "))
            app.tapText("Wi-Fi로 받기")
            app.staysAway(underWay)
            assertThat(server.requests()).isEmpty()
        } finally {
            app.freeStorage()
        }
        app.device.pressHome()
        app.launch()
        app.gone(By.textContains("저장공간이 "))
        app.tapText("Wi-Fi로 받기")
        app.see(underWay)
    }

    @Test
    fun 녹음하는_중에_켜면_가리지_않는다() {
        app.launch()
        app.tapText("나중에")
        app.gone(offer)
        app.startRecording()
        app.swipeAway()
        app.launch()
        app.see(By.textContains("녹음 중"))
        app.staysAway(offer)
    }

    @Test
    fun 공유로_켜면_가리지_않는다() {
        shared.share(listOf(shared.add(silence(seconds = 1), "가 회의.wav", "audio/x-wav")))
        app.seeText("가 회의.wav")
        app.staysAway(offer)
    }

    @Test
    fun 안내가_떠_있을_때_공유하면_비켜_준다() {
        app.launch()
        app.see(offer)
        shared.share(listOf(shared.add(silence(seconds = 1), "가 회의.wav", "audio/x-wav")))
        app.seeText("가 회의.wav")
        app.gone(offer)
    }

    @Test
    fun 앱_잠금은_푼_뒤에_안내한다() {
        app.turnOn("lock", "is_on")
        app.shell("locksettings set-pin $PIN")
        try {
            app.launch()
            app.staysAway(offer)
            app.shell("input text $PIN")
            app.shell("input keyevent KEYCODE_ENTER")
            app.see(offer)
        } finally {
            app.shell("locksettings clear --old $PIN")
        }
    }

    /** 소리 없는 WAV. 16 kHz, 16비트, 모노. */
    private fun silence(seconds: Int): ByteArray {
        val size = seconds * 16_000 * 2
        return ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()).putInt(36 + size).put("WAVEfmt ".toByteArray())
            putInt(16).putShort(1).putShort(1).putInt(16_000).putInt(32_000).putShort(2).putShort(16)
            put("data".toByteArray()).putInt(size)
        }.array()
    }

    private companion object {
        const val ASR = "asr-q8_0"
        const val PIN = "4826"
    }
}
