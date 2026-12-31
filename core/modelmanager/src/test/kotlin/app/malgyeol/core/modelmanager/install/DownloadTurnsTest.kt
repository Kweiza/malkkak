package app.malgyeol.core.modelmanager.install

import app.malgyeol.core.modelmanager.InstallProblem
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Test

/** 어느 모델을 먼저 받는지. 받는 데 걸리는 시간은 가짜 시계로 흐른다. */
@OptIn(ExperimentalCoroutinesApi::class)
class DownloadTurnsTest {
    private val turns = DownloadTurns()
    private val log = mutableListOf<String>()

    /** [seconds] 초 걸리는 내려받기. 끊겼다 이으면 남은 만큼만 받는다. */
    private inner class Model(val name: String, val isOptional: Boolean, val seconds: Int) {
        var received = 0

        suspend fun download(fail: Exception? = null): String = turns.take(isOptional, onWait = { log += "$name 기다림" }) {
            log += "$name $received"
            while (received < seconds) {
                delay(1_000)
                received++
                if (fail != null) throw fail
            }
            log += "$name 끝"
            name
        }
    }

    private val npu = Model("npu", isOptional = true, seconds = 10)
    private val asr = Model("asr", isOptional = false, seconds = 5)
    private val speakers = Model("speakers", isOptional = false, seconds = 2)

    private fun CoroutineScope.start(model: Model) = launch { model.download() }

    @Test
    fun `없어도 되는 모델이 먼저 시작했어도 비켜 주고, 나머지가 모두 끝나면 받은 데서 이어 간다`() = runTest {
        start(npu)
        advanceTimeBy(3_500)
        start(asr)
        start(speakers)
        testScheduler.advanceUntilIdle()
        val (waits, downloads) = log.partition { it.endsWith("기다림") }
        assertThat(waits).containsExactly("asr 기다림", "speakers 기다림", "npu 기다림")
        assertThat(downloads).containsExactly("npu 0", "asr 0", "asr 끝", "speakers 0", "speakers 끝", "npu 3", "npu 끝").inOrder()
        assertThat(testScheduler.currentTime).isEqualTo(3_500 + 5_000 + 2_000 + 7_000)
    }

    @Test
    fun `비켜 줄 때는 쓰던 파일을 다 닫은 뒤에 다음 모델이 시작한다`() = runTest {
        launch {
            turns.take(isOptional = true, onWait = {}) {
                try {
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) { delay(2_000) }
                    log += "npu 닫음"
                }
            }
        }
        runCurrent()
        val first = start(asr)
        first.join()
        assertThat(log).containsExactly("asr 기다림", "npu 닫음", "asr 0", "asr 끝").inOrder()
        assertThat(testScheduler.currentTime).isEqualTo(2_000 + 5_000)
        coroutineContext.cancelChildren()
    }

    @Test
    fun `나중에 맡긴 없어도 되는 모델은 앞의 것이 모두 끝나기를 기다린다`() = runTest {
        start(asr)
        start(npu)
        start(speakers)
        testScheduler.advanceUntilIdle()
        assertThat(log.filter { it.endsWith("끝") }).containsExactly("asr 끝", "speakers 끝", "npu 끝").inOrder()
        assertThat(log.count { it == "npu 0" }).isEqualTo(1)
    }

    @Test
    fun `있어야 하는 모델이 멈추거나 끊기면 없어도 되는 모델이 이어 간다`() = runTest {
        start(npu)
        val stopped = start(asr)
        val lost = async { runCatching { speakers.download(fail = IOException("끊겼다")) } }
        advanceTimeBy(1_500)
        stopped.cancel()
        testScheduler.advanceUntilIdle()
        assertThat(lost.await().exceptionOrNull()).hasMessageThat().isEqualTo("끊겼다")
        assertThat(log.last()).isEqualTo("npu 끝")
    }

    @Test
    fun `없어도 되는 모델의 실패와 취소는 그대로 알리고 차례를 내놓는다`() = runTest {
        supervisorScope {
            val failed = async { npu.download(fail = InstallFailure(InstallProblem(InstallProblem.Kind.SERVER_REFUSED, 404))) }
            assertThat(runCatching { failed.await() }.exceptionOrNull()).isInstanceOf(InstallFailure::class.java)
            val stopped = async { npu.download() }
            runCurrent()
            stopped.cancel()
            assertThat(runCatching { stopped.await() }.exceptionOrNull()).isInstanceOf(CancellationException::class.java)
            assertThat(asr.download()).isEqualTo("asr")
            assertThat(log).doesNotContain("asr 기다림")
        }
    }
}
