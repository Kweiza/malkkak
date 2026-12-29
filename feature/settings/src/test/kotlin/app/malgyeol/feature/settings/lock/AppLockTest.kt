package app.malgyeol.feature.settings.lock

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import app.malgyeol.core.common.SettingsFile
import app.malgyeol.core.common.SpareSpace
import app.malgyeol.core.database.EditRunner
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AppLockTest {
    @get:Rule val folder = TemporaryFolder()
    private var now = 1_000L

    /** 앱을 새로 켠 것과 같다. 켠 동안 [use] 를 한다. */
    private fun launch(use: suspend (AppLock) -> Unit) = runBlocking {
        val scope = CoroutineScope(Dispatchers.IO + Job())
        val store = PreferenceDataStoreFactory.create(scope = scope) { folder.root.resolve("lock.preferences_pb") }
        val lock = AppLock(SettingsFile(store, EditRunner(SpareSpace(folder.root.resolve("spare")) { 0 }, scope)), scope) { now }
        withTimeout(10_000) { while (lock.isOn == null) delay(5) }
        use(lock)
        scope.coroutineContext.job.cancelAndJoin()
    }

    private suspend fun AppLock.turn(isOn: Boolean) {
        setOn(isOn)
        withTimeout(10_000) { while (this@turn.isOn != isOn) delay(5) }
    }

    @Test
    fun `켜지 않았으면 열려 있고, 켠 자리에서는 잠기지 않으며, 다시 띄우면 잠긴 채로 시작한다`() {
        launch { lock ->
            assertThat(lock.state).isEqualTo(LockState.OPEN)
            lock.turn(true)
            assertThat(lock.state).isEqualTo(LockState.OPEN)
        }
        launch { lock ->
            assertThat(lock.state).isEqualTo(LockState.LOCKED)
            lock.unlock()
            assertThat(lock.state).isEqualTo(LockState.OPEN)
        }
    }

    @Test
    fun `잠깐 다녀온 것은 묻지 않고 1분이 지나면 다시 잠근다`() = launch { lock ->
        lock.turn(true)
        lock.onHidden()
        now += AppLock.GRACE_MILLIS - 1
        lock.onVisible()
        assertThat(lock.state).isEqualTo(LockState.OPEN)

        lock.onHidden()
        now += AppLock.GRACE_MILLIS
        lock.onVisible()
        assertThat(lock.state).isEqualTo(LockState.LOCKED)

        // 본인 확인 창이 앱을 가렸다 돌아와도 그대로 잠겨 있다.
        lock.onHidden()
        lock.onVisible()
        assertThat(lock.state).isEqualTo(LockState.LOCKED)

        // 그 창에서 1분 넘게 걸려도 확인한 뒤에는 다시 묻지 않는다.
        lock.onHidden()
        now += AppLock.GRACE_MILLIS
        lock.unlock()
        lock.onVisible()
        assertThat(lock.state).isEqualTo(LockState.OPEN)
    }

    @Test
    fun `끄면 오래 다녀와도 묻지 않는다`() = launch { lock ->
        lock.turn(true)
        lock.turn(false)
        lock.onHidden()
        now += 10 * AppLock.GRACE_MILLIS
        lock.onVisible()
        assertThat(lock.state).isEqualTo(LockState.OPEN)
    }
}
