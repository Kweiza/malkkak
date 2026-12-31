package app.malgyeol.core.engine

import app.malgyeol.core.inference.ComputeDevice
import app.malgyeol.core.inference.EngineEvent
import app.malgyeol.core.inference.EngineException
import app.malgyeol.core.inference.EngineFailure
import app.malgyeol.core.inference.Placement
import app.malgyeol.core.inference.ResumePoint
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertThrows
import org.junit.Test

class HandoffTest {
    private val handoff = Handoff<Int>()

    private fun chunk(value: Int) = EngineEvent.Chunk(value, ResumePoint(value.toLong()), Placement(ComputeDevice.CPU, 0.0))

    @Test
    fun `받는 쪽이 처리를 마칠 때까지 엔진은 다음 조각으로 가지 않는다`() = runBlocking<Unit> {
        val order = CopyOnWriteArrayList<String>()
        val engine = thread {
            for (i in 1..3) {
                order += "만듦 $i"
                handoff.deliver(chunk(i))
            }
            handoff.finish()
        }
        handoff.events.collect { event ->
            if (event is EngineEvent.Chunk) {
                Thread.sleep(20)
                order += "저장 ${event.output}"
            }
        }
        engine.join()
        assertThat(order).containsExactly("만듦 1", "저장 1", "만듦 2", "저장 2", "만듦 3", "저장 3").inOrder()
    }

    @Test
    fun `받는 쪽이 떠나면 기다리던 엔진이 풀려나 멈추라는 답을 받는다`() = runBlocking<Unit> {
        var answer: Boolean? = null
        val engine = thread {
            handoff.deliver(chunk(1))
            answer = handoff.deliver(chunk(2))
        }
        handoff.events.first()
        handoff.abandon()
        engine.join(5_000)
        assertThat(answer).isFalse()
    }

    @Test
    fun `엔진이 죽으면 까닭이 흐름의 예외로 나온다`() {
        handoff.stop(EngineException(EngineFailure.OUT_OF_MEMORY, "시험"))
        val thrown = assertThrows(EngineException::class.java) { runBlocking { handoff.events.toList() } }
        assertThat(thrown.failure).isEqualTo(EngineFailure.OUT_OF_MEMORY)
    }

    @Test
    fun `엔진이 오래 아무것도 주지 않으면 죽은 것으로 보고, 받는 쪽이 쉬는 동안은 세지 않는다`() {
        val handoff = Handoff<Int>(patience = 300.milliseconds)
        val got = CopyOnWriteArrayList<Int>()
        val engine = thread { for (i in 1..2) handoff.deliver(chunk(i)) }
        val thrown = assertThrows(EngineException::class.java) {
            runBlocking {
                handoff.events.collect { event ->
                    delay(500)
                    got += (event as EngineEvent.Chunk).output
                }
            }
        }
        engine.join()
        assertThat(got).containsExactly(1, 2).inOrder()
        assertThat(thrown.failure).isEqualTo(EngineFailure.ENGINE_DIED)
    }

    @Test
    fun `푼 조각의 수를 소리의 자리로 옮긴다`() {
        assertThat((0..4).map { sampleAt(it, 4, start = 200, total = 1_000) }).containsExactly(200L, 400L, 600L, 800L, 1_000L).inOrder()
        assertThat(sampleAt(0, 0, start = 200, total = 1_000)).isEqualTo(200)
        // 하루치를 천 조각으로 나눠도 넘치지 않는다.
        assertThat(sampleAt(1_000, 1_000, start = 0, total = 86_400L * 16_000)).isEqualTo(86_400L * 16_000)
    }

    @Test
    fun `기다리다 끊는 것은 CPU 로 이을 수 있는 NPU 뿐이다`() {
        assertThat(ComputeDevice.entries.filter { patienceFor(it).isFinite() }).containsExactly(ComputeDevice.NPU)
    }

    @Test
    fun `끝맺지 않고 멈춘 것을 끝난 것으로 넘기지 않는다`() {
        handoff.stop(null)
        assertThrows(EngineException::class.java) { runBlocking { handoff.events.toList() } }
    }
}
