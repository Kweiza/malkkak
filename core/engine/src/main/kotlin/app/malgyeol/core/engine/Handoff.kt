package app.malgyeol.core.engine

import app.malgyeol.core.inference.EngineEvent
import app.malgyeol.core.inference.EngineException
import app.malgyeol.core.inference.EngineFailure
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration

/**
 * Binder 스레드가 준 것을 흐름으로 옮긴다. 흐름을 모으는 쪽이 다 처리할 때까지 주는 쪽을 붙잡아 둔다.
 *
 * 그래서 저장이 끝나기 전에는 엔진이 다음 조각을 시작하지 않고, 받는 쪽이 오래 멈춰 있으면(기기가
 * 뜨거울 때) 엔진도 함께 쉰다.
 *
 * @param patience 엔진이 이보다 오래 아무것도 주지 않으면 죽은 것으로 본다. 받는 쪽이 쉬는 시간은 들지 않는다.
 */
internal class Handoff<T>(private val patience: Duration = Duration.INFINITE) {
    private class Delivery<T>(val event: EngineEvent<T>) {
        val isHandled = CompletableDeferred<Unit>()
    }

    private val deliveries = Channel<Delivery<T>>(Channel.RENDEZVOUS)
    private val isAbandoned = CompletableDeferred<Unit>()

    /** 처리될 때까지 부른 스레드를 막는다. 받는 쪽이 떠났으면 false. */
    fun deliver(event: EngineEvent<T>): Boolean = runBlocking {
        val delivery = Delivery(event)
        val isTaken = select {
            deliveries.onSend(delivery) { true }
            isAbandoned.onAwait { false }
        }
        isTaken && select {
            delivery.isHandled.onAwait { true }
            isAbandoned.onAwait { false }
        }
    }

    /** 엔진이 끝까지 갔다. */
    fun finish() {
        deliver(EngineEvent.Finished)
        deliveries.close()
    }

    /** 엔진이 멈췄다. [cause] 가 null 이면 취소다. */
    fun stop(cause: Throwable?) {
        deliveries.close(cause)
    }

    fun abandon() {
        isAbandoned.complete(Unit)
    }

    /** 엔진이 실패하면 그 예외로 끝난다. 끝까지 가지 않고 멈춘 것을 끝난 것처럼 넘기지 않는다. */
    val events: Flow<EngineEvent<T>> = flow {
        while (true) {
            val received = withTimeoutOrNull(patience) { deliveries.receiveCatching() }
                ?: throw noAnswer(patience)
            received.exceptionOrNull()?.let { throw it }
            val delivery = received.getOrNull() ?: break
            emit(delivery.event)
            delivery.isHandled.complete(Unit)
            if (delivery.event is EngineEvent.Finished) return@flow
        }
        throw EngineException(EngineFailure.INTERNAL, "엔진이 끝맺지 않고 멈췄다")
    }
}

internal fun noAnswer(patience: Duration) = EngineException(EngineFailure.ENGINE_DIED, "$patience 동안 답이 없다")
