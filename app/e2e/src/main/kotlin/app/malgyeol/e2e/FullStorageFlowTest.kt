package app.malgyeol.e2e

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 저장공간이 하나도 남지 않은 기기에서 앱을 쓴다. 적지 못해도 앱은 죽지 않는다. */
@RunWith(AndroidJUnit4::class)
class FullStorageFlowTest {
    private val app = MalgyeolRobot()

    @Before
    fun setUp() {
        app.freeStorage()
        app.prepare()
    }

    @After
    fun tearDown() {
        app.forceStop()
        app.freeStorage()
    }

    @Test
    fun 전사를_시키면_자리가_모자라다고_하고_비운_뒤에_이어서_한다() {
        app.seedRecording(TITLE, SECONDS, LINES, then = listOf("DELETE FROM processing_runs"))
        app.seedModel(ASR_MODEL)
        app.launch() // 넉넉할 때 한 번 열어 자리를 잡아 둔다.
        app.seeText(TITLE)
        app.forceStop()

        app.fillStorageFully()
        app.launch()
        app.tapText(TITLE)
        app.seeText("전사 시작")
        app.useUpStorage() // 앱이 뜨면서 내놓은 자리까지 다른 앱이 가져갔다.
        val process = app.shell("pidof ${app.packageName}")
        app.tapText("전사 시작")
        app.tapText("화자 없이 전사")
        app.see(By.textStartsWith("저장공간이 모자라요"))
        assertThat(app.shell("pidof ${app.packageName}")).isEqualTo(process)

        app.freeStorage()
        app.tapText("이어서 하기")
        // 심은 모델은 껍데기라 열지 못한다. 처리가 거기까지 갔다는 뜻이다.
        app.see(By.textStartsWith("모델 파일을 열지 못했어요"))
    }

    private companion object {
        const val TITLE = "꽉 찬 날"
        const val SECONDS = 30
        const val ASR_MODEL = "asr-q8_0"
        val LINES = listOf(Spoken(0, 1_000 to "안녕하세요"))
    }
}
