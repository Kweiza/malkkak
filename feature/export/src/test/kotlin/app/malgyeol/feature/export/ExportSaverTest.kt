package app.malgyeol.feature.export

import android.content.Context
import android.net.Uri
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.util.concurrent.CountDownLatch
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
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
    private fun saver(io: CoroutineDispatcher = Dispatchers.IO) = ExportSaver(
        ExportWriter(context, TemporaryExports(context, Dispatchers.IO), io),
        context.getSharedPreferences("exports", Context.MODE_PRIVATE), scope,
    )

    private suspend fun ExportSaver.settled() = withTimeout(20_000) { state.first { it != SaveState.Working } }

    private val target by lazy { File(folder.root, "회의.txt").apply { createNewFile() } }

    /** [content] 를 담아 고르러 갔다 왔다. */
    private fun asked(content: File) = AskedExport(ExportPayload.Stored("회의.txt", "text/plain", content), at = 0)

    @Test
    fun `끝까지 쓰면 알리고 다음 실행에는 아무 말도 하지 않는다`() = runBlocking<Unit> {
        val saver = saver()
        saver.save(asked(folder.newFile().apply { writeText("가나다") }), Uri.fromFile(target))
        assertThat(saver.settled()).isEqualTo(SaveState.Saved)
        assertThat(target.readText()).isEqualTo("가나다")
        assertThat(saver().state.value).isEqualTo(SaveState.Idle)
        saver.acknowledge()
        assertThat(saver.state.value).isEqualTo(SaveState.Idle)
    }

    @Test
    fun `쓰다 앱이 꺼지면 다음 실행에서 어느 파일인지 알린다`() = runBlocking<Unit> {
        val held = HeldDispatcher()
        val dying = saver(held)
        dying.save(asked(folder.newFile()), Uri.fromFile(target))
        assertThat(dying.state.value).isEqualTo(SaveState.Working)

        val next = saver()
        assertThat(next.state.value).isEqualTo(SaveState.Interrupted("회의.txt"))
        next.acknowledge()
        assertThat(saver().state.value).isEqualTo(SaveState.Idle)
        held.release()
        dying.settled()
    }

    @Test
    fun `못 쓰면 실패라고 말한다`() = runBlocking<Unit> {
        val saver = saver()
        saver.save(asked(File(folder.root, "없는 파일")), Uri.fromFile(target))
        assertThat(saver.settled()).isEqualTo(SaveState.Failed)
        assertThat(saver().state.value).isEqualTo(SaveState.Idle)
    }

    /** 풀어 줄 때까지 아무것도 돌리지 않는다. */
    private class HeldDispatcher : CoroutineDispatcher() {
        private val gate = CountDownLatch(1)
        fun release() = gate.countDown()
        override fun dispatch(context: CoroutineContext, block: Runnable) = Dispatchers.IO.dispatch(context) { gate.await(); block.run() }
    }
}
