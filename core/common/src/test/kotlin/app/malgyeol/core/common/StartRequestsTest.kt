package app.malgyeol.core.common

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

class StartRequestsTest {
    /** 시스템이 매긴 마지막 번호. 배달된 번호보다 앞설 수 있다. */
    private var issued = 0
    private var stopped = false
    private var rounds = 0
    private val starts = StartRequests()

    private fun stopSelfResult(startId: Int): Boolean = (startId == issued).also { if (it) stopped = true }

    private fun deliver(startId: Int) = starts.onReceived(startId)

    @Test
    fun `새 요청이 없으면 한 번 일하고 끝낸다`() = runTest {
        issued = 1
        deliver(1)
        starts.handleAll(::stopSelfResult) { rounds++ }
        assertThat(rounds).isEqualTo(1)
        assertThat(stopped).isTrue()
    }

    @Test
    fun `번호만 매겨지고 아직 배달되지 않았으면 헛돌지 않고 기다린다`() = runTest {
        issued = 2
        deliver(1)
        val worker = launch { starts.handleAll(::stopSelfResult) { rounds++ } }
        runCurrent() // 헛돌면 여기서 돌아오지 않는다.
        assertThat(rounds).isEqualTo(1)
        assertThat(worker.isActive).isTrue()

        deliver(2)
        runCurrent()
        assertThat(rounds).isEqualTo(2)
        assertThat(stopped).isTrue()
    }

    @Test
    fun `일하는 사이에 온 요청은 한 번 더 일해서 처리한다`() = runTest {
        issued = 1
        deliver(1)
        starts.handleAll(::stopSelfResult) {
            if (++rounds == 1) {
                issued = 2
                deliver(2)
            }
        }
        assertThat(rounds).isEqualTo(2)
    }
}
