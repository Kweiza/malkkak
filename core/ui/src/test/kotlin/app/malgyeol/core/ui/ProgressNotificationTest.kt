package app.malgyeol.core.ui

import android.app.Notification
import android.app.NotificationManager
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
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
    private val manager = RuntimeEnvironment.getApplication().getSystemService(NotificationManager::class.java)
    private val progress = ProgressNotification(manager, ID)
    private val states = MutableStateFlow("0%")

    private fun shown(): String? = shadowOf(manager).getNotification(ID)?.tickerText?.toString()

    private suspend fun follow() = progress.follow(states) { Notification().apply { tickerText = it } }

    /**
     * 일이 끝나면 시스템이 알림을 거둔다. 그 뒤에 마지막 상태가 늦게 닿아 다시 올린 것은 거둘 사람이 없다.
     * 시스템이 거둔 순간을 여기서는 만들 수 없어, 따라 고치기가 멈춘 뒤에 남은 것이 없는지 본다.
     */
    @Test
    fun `따라 고치기를 멈추면 알림이 남지 않는다`() = runTest {
        val following = launch { follow() }
        runCurrent()
        assertThat(shown()).isEqualTo("0%")
        following.cancelAndJoin()
        assertThat(shown()).isNull()
    }

    /** 자주 바꾸면 시스템이 버리고, 알림을 그리느라 하던 일도 느려진다. */
    @Test
    fun `자주 바뀌면 드문드문, 마지막 것까지 고친다`() = runTest {
        val following = launch { follow() }
        runCurrent()
        for (percent in 1..9) { states.value = "$percent%"; runCurrent() }
        assertThat(shown()).isEqualTo("0%")
        advanceTimeBy(1_001)
        assertThat(shown()).isEqualTo("9%")
        following.cancelAndJoin()
    }

    /** 충전하는 동안의 작업과 줄을 비우는 작업은 겹칠 수 있고, 둘이 보이는 것은 같다. */
    @Test
    fun `같은 알림을 따라 고치던 둘 가운데 하나가 먼저 끝나도 남은 쪽의 알림은 그대로다`() = runTest {
        val first = launch { follow() }
        val second = launch { follow() }
        runCurrent()
        first.cancelAndJoin()
        assertThat(shown()).isEqualTo("0%")
        second.cancelAndJoin()
        assertThat(shown()).isNull()
    }

    private companion object {
        const val ID = 7
    }
}
