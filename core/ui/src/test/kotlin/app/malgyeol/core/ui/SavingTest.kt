package app.malgyeol.core.ui

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SavingTest {
    @Test
    fun `다 적은 뒤에 한 번만 닫고, 닫히는 동안 눌러도 다시 적지 않는다`() = runTest {
        val saving = Saving(backgroundScope)
        val disk = CompletableDeferred<Boolean>()
        var writes = 0
        var closes = 0
        val press = { saving.start(close = { closes++ }) { writes++; disk.await() } }

        press()
        press()
        runCurrent()
        assertThat(writes to closes).isEqualTo(1 to 0)
        assertThat(saving.isLocked).isTrue()

        disk.complete(true)
        runCurrent()
        assertThat(closes).isEqualTo(1)
        assertThat(saving.isLocked).isTrue() // 닫히는 동안 친 글도 남지 않는다.
        press()
        runCurrent()
        assertThat(writes to closes).isEqualTo(1 to 1)
    }

    @Test
    fun `적지 못하면 닫지 않고 다시 누를 수 있다`() = runTest {
        val saving = Saving(backgroundScope)
        val results = ArrayDeque(listOf(false, true))
        var closes = 0
        val press = { saving.start(close = { closes++ }) { results.removeFirst() } }

        press()
        runCurrent()
        assertThat(closes).isEqualTo(0)
        assertThat(saving.isLocked).isFalse()
        press()
        runCurrent()
        assertThat(closes).isEqualTo(1)
    }
}
