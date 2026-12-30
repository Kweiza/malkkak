package app.malgyeol.core.ui

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.Service
import android.content.Intent
import android.os.IBinder
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ForegroundWorkTest {
    class Worker : Service() {
        override fun onBind(intent: Intent?): IBinder? = null
    }

    private val service = Robolectric.setupService(Worker::class.java)

    private fun start() = ForegroundWork.start(service, 1, Notification())

    @Test
    fun `포그라운드에 오르면 그렇다고 답한다`() {
        assertThat(start()).isTrue()
        assertThat(shadowOf(service).lastForegroundNotificationId).isEqualTo(1)
    }

    /** 24시간에 6시간인 몫을 다 쓰고 앱이 뒤에 있을 때다. */
    @Test
    fun `시스템이 막으면 튕기지 않고 오르지 못했다고 답한다`() {
        shadowOf(service).setThrowInStartForeground(ForegroundServiceStartNotAllowedException("Time limit already exhausted"))
        assertThat(start()).isFalse()
    }
}
