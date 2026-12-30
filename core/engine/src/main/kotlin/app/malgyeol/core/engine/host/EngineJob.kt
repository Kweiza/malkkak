package app.malgyeol.core.engine.host

import app.malgyeol.core.engine.ipc.IEngineCallback
import app.malgyeol.core.engine.ipc.PlacementMessage
import app.malgyeol.core.inference.EngineFailure
import app.malgyeol.core.inference.Placement

/** 엔진 프로세스가 맡은 일 하나. */
internal interface EngineJob {
    /** 녹음하는 동안 도는 일이다. 녹음 스레드가 늘 먼저 CPU 를 얻게 한다. */
    val yieldsToRecording: Boolean

    /** 모델을 열고 끝까지 돌린 뒤 닫는다. 받는 쪽이 더 받지 않겠다고 하면 거기서 그만둔다. */
    fun run(callback: IEngineCallback): Outcome
}

/** 모델을 내린 뒤에야 정해진다. */
internal sealed interface Outcome {
    data object Finished : Outcome
    data object Cancelled : Outcome
    data class Failed(val failure: EngineFailure, val detail: String) : Outcome
}

internal fun Placement.toMessage() = PlacementMessage().also {
    it.device = device?.name
    it.acceleratorShare = acceleratorShare ?: Double.NaN
}
