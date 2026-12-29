package app.malgyeol.core.engine.host

import app.malgyeol.core.engine.ipc.IEngineCallback
import app.malgyeol.core.inference.EngineFailure
import app.malgyeol.core.inference.Placement

/** 엔진 프로세스가 맡은 일 하나. [run] 은 일꾼 스레드에서, [cancel] 은 아무 스레드에서나 불린다. */
internal interface EngineJob {
    /** 모델을 열고 끝까지 돌린 뒤 닫는다. */
    fun run(callback: IEngineCallback): Outcome

    fun cancel()
}

/** 모델을 내린 뒤에야 정해진다. */
internal sealed interface Outcome {
    data class Finished(val placement: Placement) : Outcome
    data object Cancelled : Outcome
    data class Failed(val failure: EngineFailure, val detail: String) : Outcome
}

/**
 * 취소할 손잡이. 네이티브 객체를 닫은 뒤에 늦게 온 취소가 죽은 주소를 건드리지 않게 한다.
 *
 * 객체가 생기기 전에 취소가 먼저 올 수도 있다. 그때는 생기자마자 취소한다.
 */
internal class CancelSwitch {
    private var isCancelled = false
    private var action: (() -> Unit)? = null

    @Synchronized
    fun cancel() {
        isCancelled = true
        action?.invoke()
    }

    @Synchronized
    fun arm(cancel: () -> Unit) {
        action = cancel
        if (isCancelled) cancel()
    }

    @Synchronized
    fun disarm() {
        action = null
    }

    val wasCancelled: Boolean @Synchronized get() = isCancelled
}
