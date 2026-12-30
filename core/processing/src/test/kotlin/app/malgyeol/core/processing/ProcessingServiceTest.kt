package app.malgyeol.core.processing

import android.app.ForegroundServiceStartNotAllowedException
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ProcessingServiceTest {
    /** 24시간에 6시간인 몫을 다 쓰고 앱이 뒤에 있을 때다. 이때 하려던 일을 버리면 앱을 다시 열 때까지 줄이 멈춘다. */
    @Test
    fun `포그라운드에 오르지 못하면 튕기지 않고 줄을 시스템의 작업에 맡긴 뒤 멈춘다`() {
        val app = RuntimeEnvironment.getApplication().apply { addLaunchScreen() }
        var handovers = 0
        // onCreate 가 Hilt 로 채우는 것을 여기서 채운다. 나머지는 이 길에서 쓰지 않는다.
        val service = Robolectric.buildService(ProcessingService::class.java).get().apply {
            notifications = ProcessingNotification(app)
            handover = object : QueueHandover {
                override fun schedule() { handovers++ }
            }
        }
        shadowOf(service).setThrowInStartForeground(ForegroundServiceStartNotAllowedException("Time limit already exhausted"))
        service.onStartCommand(null, 0, 1)
        assertThat(handovers).isEqualTo(1)
        assertThat(shadowOf(service).isStoppedBySelf).isTrue()
    }
}
