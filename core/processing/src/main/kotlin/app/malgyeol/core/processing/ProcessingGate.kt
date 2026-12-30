package app.malgyeol.core.processing

import app.malgyeol.core.audio.recorder.Recorder
import app.malgyeol.core.audio.recorder.isBusy
import app.malgyeol.core.database.model.PauseReason
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/** 지금 계산해도 되는지. */
interface ProcessingGate {
    /**
     * 쉬어야 할 까닭. 계속해도 되면 null. 모으기 시작하면 지금 값부터 나온다.
     *
     * - [PauseReason.RECORDING]: 하던 조각을 버리고 엔진을 곧바로 놓는다.
     * - [PauseReason.HEAT]: 하던 조각까지 마치고 엔진을 띄운 채 기다린다. 도는 중에 짧게 쉬는 것은 쉰다고 적지 않는다([RestStop]).
     * - [PauseReason.CHARGER]: 하던 조각까지 마치고, 기다리지 말고 물러난다. 기다리는 동안에도 배터리를 쓴다.
     */
    val blockedBy: Flow<PauseReason?>
}

internal class DeviceGate @Inject constructor(
    recorder: Recorder,
    heat: HeatMonitor,
    monitor: PowerMonitor,
) : ProcessingGate {
    override val blockedBy: Flow<PauseReason?> =
        combine(recorder.state, heat.isHot, monitor.power) { recording, isHot, power ->
            blockedBy(recording.isBusy, isHot, power)
        }.distinctUntilChanged()
}

/** 녹음이 먼저다. 추론이 CPU 를 다 쓰면 녹음이 표본을 놓칠 수 있다. */
internal fun blockedBy(isRecording: Boolean, isHot: Boolean, power: Power): PauseReason? = when {
    isRecording -> PauseReason.RECORDING
    power.isBelow(STOP_PERCENT) -> PauseReason.CHARGER
    isHot -> PauseReason.HEAT
    else -> null
}
