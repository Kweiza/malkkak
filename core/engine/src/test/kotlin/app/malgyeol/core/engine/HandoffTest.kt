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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertThrows
import org.junit.Test

class HandoffTest {
    private val handoff = Handoff<Int>()

    private fun chunk(value: Int) = EngineEvent.Chunk(value, ResumePoint(value.toLong()))

    @Test
    fun `받는 쪽이 처리를 마칠 때까지 엔진은 다음 조각으로 가지 않는다`() = runBlocking<Unit> {
        val order = CopyOnWriteArrayList<String>()
        val engine = thread {
            for (i in 1..3) {
                order += "만듦 $i"
                handoff.deliver(chunk(i))
            }
            handoff.finish(EngineEvent.Finished(Placement(ComputeDevice.CPU, 0.0)))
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
        assertThat(handoff.hasStopped.isCompleted).isTrue()
    }

    @Test
    fun `끝맺지 않고 멈춘 것을 끝난 것으로 넘기지 않는다`() {
        handoff.stop(null)
        assertThrows(EngineException::class.java) { runBlocking { handoff.events.toList() } }
    }
}
