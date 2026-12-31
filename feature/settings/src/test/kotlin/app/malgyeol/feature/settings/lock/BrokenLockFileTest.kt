package app.malgyeol.feature.settings.lock

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import app.malgyeol.core.common.SettingsFile
import app.malgyeol.core.common.SpareSpace
import app.malgyeol.core.common.startOver
import app.malgyeol.core.database.EditRunner
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BrokenLockFileTest {
    @get:Rule val folder = TemporaryFolder()

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val edits by lazy { EditRunner(SpareSpace(folder.root.resolve("spare")) { 0 }, scope) }

    @After
    fun tearDown() = scope.cancel()

    /** 잠가 두었는지 알 길이 없다. 잠그지 않았던 사람은 한 번 확인하고 끄면 되지만, 잠갔던 사람의 녹음은 열어 보이면 안 된다. */
    @Test
    fun `잠금 설정 파일이 깨져 있으면 잠긴 채로 시작한다`() {
        val context = RuntimeEnvironment.getApplication()
        context.filesDir.resolve("datastore").apply { mkdirs() }.resolve("lock.preferences_pb").writeBytes(ByteArray(64) { 0x7f })
        assertThat(AppLock(context, edits, scope).stateAtStart()).isEqualTo(LockState.LOCKED)
    }

    /** 빈 파일은 깨진 것이 아니라 아무것도 적지 않은 설정으로 읽힌다. */
    @Test
    fun `잠금 설정 파일이 잘려서 비었으면 잠긴 채로 시작한다`() {
        assertThat(lockWith(folder.newFile("lock.preferences_pb")).stateAtStart()).isEqualTo(LockState.LOCKED)
    }

    @Test
    fun `잠금을 켠 적이 없거나 껐으면 열린 채로 시작한다`() = runBlocking<Unit> {
        val file = folder.root.resolve("lock.preferences_pb")
        val first = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val lock = lockWith(file, first)
        assertThat(lock.stateAtStart()).isEqualTo(LockState.OPEN)
        assertThat(file.exists()).isFalse()
        lock.setOn(false)
        first.coroutineContext.job.cancelAndJoin()

        assertThat(file.exists()).isTrue()
        assertThat(lockWith(file).stateAtStart()).isEqualTo(LockState.OPEN)
    }

    /** 앱이 여는 파일은 프로세스에 하나라 시험마다 새로 열 수 없다. 여는 법만 같게 한다. */
    private fun lockWith(file: File, scope: CoroutineScope = this.scope) =
        AppLock(SettingsFile(PreferenceDataStoreFactory.create(startOver(), listOf(LostLock(file)), scope) { file }, edits), scope) { 0 }

    private fun AppLock.stateAtStart(): LockState = runBlocking {
        withTimeout(10_000) { while (isOn == null) delay(5) }
        state
    }
}
