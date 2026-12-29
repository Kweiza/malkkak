package app.malgyeol.core.processing

import android.content.Context
import android.os.PowerManager
import app.malgyeol.core.audio.recorder.Recorder
import app.malgyeol.core.audio.recorder.isBusy
import app.malgyeol.core.database.model.PauseReason
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.Executor
import javax.inject.Inject
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged

/** 지금 계산해도 되는지. */
interface ProcessingGate {
    /**
     * 쉬어야 할 까닭. 계속해도 되면 null. 모으기 시작하면 지금 값부터 나온다.
     *
     * - [PauseReason.RECORDING]: 하던 조각을 버리고 엔진을 곧바로 놓는다.
     * - [PauseReason.HEAT]: 하던 조각까지 마치고 엔진을 띄운 채 기다린다.
     * - [PauseReason.CHARGER]: 하던 조각까지 마치고, 기다리지 말고 물러난다. 기다리는 동안에도 배터리를 쓴다.
     */
    val blockedBy: Flow<PauseReason?>
}

internal class DeviceGate @Inject constructor(
    @param:ApplicationContext private val context: Context,
    recorder: Recorder,
    monitor: PowerMonitor,
) : ProcessingGate {
    override val blockedBy: Flow<PauseReason?> =
        combine(recorder.state, thermalStatus(), monitor.power) { recording, heat, power ->
            blockedBy(recording.isBusy, heat, power)
        }.distinctUntilChanged()

    private fun thermalStatus(): Flow<Int> = callbackFlow {
        val power = context.getSystemService(PowerManager::class.java)
        val listener = PowerManager.OnThermalStatusChangedListener { trySend(it) }
        trySend(power.currentThermalStatus)
        power.addThermalStatusListener(Executor(Runnable::run), listener)
        awaitClose { power.removeThermalStatusListener(listener) }
    }.conflate()
}

/** 녹음이 먼저다. 추론이 CPU 를 다 쓰면 녹음이 표본을 놓칠 수 있다. */
internal fun blockedBy(isRecording: Boolean, thermalStatus: Int, power: Power): PauseReason? = when {
    isRecording -> PauseReason.RECORDING
    power.isBelow(STOP_PERCENT) -> PauseReason.CHARGER
    thermalStatus >= PowerManager.THERMAL_STATUS_SEVERE -> PauseReason.HEAT
    else -> null
}
