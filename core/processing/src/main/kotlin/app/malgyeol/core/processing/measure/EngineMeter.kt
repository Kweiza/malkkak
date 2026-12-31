package app.malgyeol.core.processing.measure

import app.malgyeol.core.inference.ComputeDevice
import app.malgyeol.core.inference.EngineEvent
import app.malgyeol.core.inference.EngineReport
import app.malgyeol.core.inference.Placement
import app.malgyeol.core.inference.SpeechAudio
import app.malgyeol.core.inference.VerifiedModel
import app.malgyeol.core.inference.joined
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch

/** 엔진이 내는 것을 그대로 흘려보내면서 시간과 메모리를 잰다. 처리와 벤치마크가 같은 자로 잰다. */
class EngineMeter @Inject constructor(private val probe: DeviceProbe) {
    /**
     * @param startSample 이번에 처리하기 시작한 자리.
     * @param onMeasured 엔진이 끝까지 갔을 때만, [EngineEvent.Finished] 를 흘려보내기 전에 한 번 불린다.
     */
    fun <T> measure(
        events: Flow<EngineEvent<T>>,
        model: VerifiedModel,
        startSample: Long,
        onMeasured: suspend (EngineMeasurement) -> Unit,
    ): Flow<EngineEvent<T>> = flow {
        coroutineScope {
            val thermalBefore = probe.thermalStatus()
            var peak: Long? = null
            fun sample() {
                peak = listOfNotNull(peak, probe.engineMemoryBytes()).maxOrNull()
            }
            val sampler = launch {
                while (true) {
                    sample()
                    delay(SAMPLE_EVERY)
                }
            }
            var report: EngineReport? = null
            var npuModel: MeasuredModel? = null
            var npuFailure: String? = null
            var openMillis = 0L
            var computeMillis = 0L
            var restMillis = 0L
            var rests = Rests(0, 0)
            val devices = mutableMapOf<ComputeDevice, Long>()
            var reached = startSample
            var placement: Placement? = null
            // 받는 쪽이 저장하고 쉬는 동안 엔진은 기다린다. 돌려준 때부터 다음 것이 올 때까지만 엔진의 시간이다.
            var handedBack = probe.clockMillis()
            events.collect { event ->
                val engineMillis = probe.clockMillis() - handedBack
                when (event) {
                    is EngineEvent.Started -> {
                        report = event.report
                        sample() // 짧은 처리는 다음 차례가 오기 전에 끝난다.
                        event.npuEncoder?.let { npuModel = MeasuredModel(it.id, it.revision, it.sha256) }
                        openMillis += engineMillis - event.report.npuCheckMillis
                    }
                    is EngineEvent.Chunk -> {
                        computeMillis += engineMillis
                        val samples = event.resume.nextSample - reached
                        placement = placement.joined(reached - startSample, event.placement, samples)
                        event.placement.device?.let { devices.merge(it, samples, Long::plus) }
                        reached = event.resume.nextSample
                    }
                    is EngineEvent.Step -> computeMillis += engineMillis
                    is EngineEvent.NpuFailed -> {
                        npuFailure = event.cause.message
                        if (report == null) openMillis += engineMillis else computeMillis += engineMillis
                        report = null
                    }
                    EngineEvent.Finished -> report?.let {
                        onMeasured(
                            EngineMeasurement(
                                model.id, model.revision, model.sha256, npuModel,
                                it.precision, it.runtime, it.settings, it.deviceName,
                                placement?.device, devices.mapValues { (_, samples) -> SpeechAudio.samplesToMillis(samples) },
                                placement?.acceleratorShare, npuFailure,
                                openMillis, computeMillis, restMillis, SpeechAudio.samplesToMillis(reached - startSample),
                                peak, thermalBefore, probe.thermalStatus(), System.currentTimeMillis(), rests,
                            ),
                        )
                    }
                }
                val handed = probe.clockMillis()
                emit(event)
                handedBack = probe.clockMillis()
                val waited = handedBack - handed
                restMillis += waited
                // 저장은 조각을 받을 때 하고 쉬는 것은 걸음 사이에서만 한다.
                if (event is EngineEvent.Step && waited >= SHORTEST_REST_MILLIS) rests = Rests(rests.count + 1, rests.millis + waited)
            }
            sampler.cancel()
        }
    }

    private companion object {
        val SAMPLE_EVERY = 1.seconds

        /** 쉬지 않는 걸음은 진행률만 적고 곧 돌아온다. 쉬는 것은 열을 다시 물을 때까지라 몇 초는 간다. */
        const val SHORTEST_REST_MILLIS = 1_000
    }
}
