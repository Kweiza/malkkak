package app.malgyeol.core.importer

import com.google.common.truth.Truth.assertThat
import kotlin.concurrent.thread
import kotlin.system.measureTimeMillis
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertThrows
import org.junit.Test

class CheckpointTest {
    private fun millisToPass(isUrgent: Boolean, chunk: Int, bytes: Int): Long {
        val rests = mutableListOf<Boolean>()
        val checkpoint = Checkpoint(Job(), MutableStateFlow(isUrgent), rests::add)
        val millis = measureTimeMillis { repeat(bytes / chunk) { checkpoint.slowDown(chunk) } }
        assertThat(rests).isEmpty()
        return millis
    }

    @Test
    fun `급한 동안에는 초당 20MB 를 넘지 않고 쉬었다고도 하지 않는다`() {
        assertThat(millisToPass(isUrgent = true, chunk = 256 * 1024, bytes = 8_000_000)).isAtLeast(350)
        // 파이프는 잘게 준다. 조각이 작아도 늦춘다.
        assertThat(millisToPass(isUrgent = true, chunk = 4 * 1024, bytes = 2_000_000)).isAtLeast(90)
        assertThat(millisToPass(isUrgent = false, chunk = 256 * 1024, bytes = 8_000_000)).isLessThan(350)
    }

    @Test
    fun `늦추는 동안 그만두면 다음 것을 읽으러 가지 않는다`() {
        val work = Job()
        val checkpoint = Checkpoint(work, MutableStateFlow(true)) {}
        thread {
            Thread.sleep(50)
            work.cancel()
        }
        assertThrows(CancellationException::class.java) { checkpoint.slowDown(bytes = 10_000_000) }
    }
}
