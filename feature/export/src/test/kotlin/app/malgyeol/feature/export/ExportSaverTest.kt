package app.malgyeol.feature.export

import android.content.Context
import android.net.Uri
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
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
class ExportSaverTest {
    @get:Rule val folder = TemporaryFolder()
    private val context = RuntimeEnvironment.getApplication()
    private val scope = CoroutineScope(Dispatchers.IO)

    @After
    fun tearDown() = scope.cancel()

    /** 앱을 새로 켠 것과 같다. */
    private fun saver() = ExportSaver(
        ExportWriter(context, TemporaryExports(context, Dispatchers.IO), Dispatchers.IO),
        context.getSharedPreferences("exports", Context.MODE_PRIVATE), scope,
    )

    private suspend fun ExportSaver.settled() = withTimeout(20_000) { state.first { it != SaveState.Working } }

    private fun target(): Uri = Uri.fromFile(File(folder.root, "회의.txt").apply { createNewFile() })

    @Test
    fun `끝까지 쓰면 알리고 다음 실행에는 아무 말도 하지 않는다`() = runBlocking<Unit> {
        val saver = saver()
        saver.save(ExportPayload.Written("회의.txt", "text/plain") { "가나다" }, target())
        assertThat(saver.settled()).isEqualTo(SaveState.Saved)
        assertThat(File(folder.root, "회의.txt").readText()).isEqualTo("가나다")
        assertThat(saver().state.value).isEqualTo(SaveState.Idle)
        saver.acknowledge()
        assertThat(saver.state.value).isEqualTo(SaveState.Idle)
    }

    @Test
    fun `쓰다 앱이 꺼지면 다음 실행에서 어느 파일인지 알린다`() = runBlocking<Unit> {
        val released = CountDownLatch(1)
        val dying = saver()
        dying.save(ExportPayload.Written("회의.txt", "text/plain") { released.await(); "가나다" }, target())
        assertThat(dying.state.value).isEqualTo(SaveState.Working)

        val next = saver()
        assertThat(next.state.value).isEqualTo(SaveState.Interrupted("회의.txt"))
        next.acknowledge()
        assertThat(saver().state.value).isEqualTo(SaveState.Idle)
        released.countDown()
        dying.settled()
    }

    @Test
    fun `못 쓰거나 무엇을 쓸지 잊었으면 실패라고 말한다`() = runBlocking<Unit> {
        val saver = saver()
        saver.save(ExportPayload.Written("회의.txt", "text/plain") { throw IOException() }, target())
        assertThat(saver.settled()).isEqualTo(SaveState.Failed)
        saver.acknowledge()
        saver.save(null, target())
        assertThat(saver.state.value).isEqualTo(SaveState.Failed)
        assertThat(saver().state.value).isEqualTo(SaveState.Idle)
    }
}
