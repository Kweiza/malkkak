package app.malgyeol.core.processing

import android.app.NotificationManager
import app.malgyeol.core.database.model.ProcessingStatus
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ProgressNotificationTest {
    private val context = RuntimeEnvironment.getApplication()
    private val shown = shadowOf(context.getSystemService(NotificationManager::class.java))

    /**
     * 처리가 끝나면 시스템이 진행 알림을 거둔다. 그 뒤에 마지막 상태가 늦게 닿아 다시 올린 것은 거둘 사람이 없다.
     * 시스템이 거둔 순간을 여기서는 만들 수 없어, 따라 고치기가 멈춘 뒤에 남은 것이 없는지 본다.
     */
    @Test
    fun `따라 고치기를 멈추면 진행 알림이 남지 않는다`() = runTest {
        context.addLaunchScreen()
        val following = launch { ProcessingNotification(context).follow(MutableStateFlow(emptyMap<String, ProcessingStatus>()), ID) }
        runCurrent()
        assertThat(shown.getNotification(ID)).isNotNull()
        following.cancelAndJoin()
        assertThat(shown.getNotification(ID)).isNull()
    }

    private companion object {
        const val ID = 7
    }
}
