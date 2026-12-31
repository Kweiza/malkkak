package app.malgyeol.core.processing.measure

import app.malgyeol.core.inference.ComputeDevice
import app.malgyeol.core.inference.EngineEvent
import app.malgyeol.core.inference.EngineReport
import app.malgyeol.core.inference.Placement
import app.malgyeol.core.inference.ResumePoint
import app.malgyeol.core.inference.VerifiedModel
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import org.junit.Test

class EngineMeterTest {
    private object Probe : DeviceProbe {
        var clock = 0L
        override fun clockMillis() = clock
        override fun thermalStatus() = 0
        override fun appMemoryBytes(): Long? = null
        override fun engineMemoryBytes(): Long = 5_000
    }

    /** 스레드가 하나라, 따로 도는 측정은 엔진이 쉬지 않고 끝까지 가는 동안 한 번도 차례를 얻지 못한다. */
    @Test
    fun `쉬지 않고 끝난 처리도 엔진의 메모리를 잰다`() = runBlocking<Unit> {
        val events = flowOf(
            EngineEvent.Started(EngineReport("q8_0", "가짜", "설정", "CPU")),
            EngineEvent.Chunk(Unit, ResumePoint(16_000), Placement(ComputeDevice.CPU, 0.0)),
            EngineEvent.Finished,
        )
        var measured: EngineMeasurement? = null
        EngineMeter(Probe).measure(events, VerifiedModel(File("m"), "asr", "r1", "q8_0", "aaa"), startSample = 0) { measured = it }.collect()
        assertThat(measured!!.peakMemoryBytes).isEqualTo(5_000)
    }

    @Test
    fun `모델을 연 시간에 NPU 를 확인한 시간은 넣지 않는다`() = runBlocking<Unit> {
        val events = flow {
            Probe.clock += 5_000
            emit(EngineEvent.Started(EngineReport("q8_0", "가짜", "설정", "NPU", npuCheckMillis = 3_000)))
            Probe.clock += 700
            emit(EngineEvent.Chunk(Unit, ResumePoint(16_000), Placement(ComputeDevice.NPU, null)))
            emit(EngineEvent.Finished)
        }
        var measured: EngineMeasurement? = null
        EngineMeter(Probe).measure(events, VerifiedModel(File("m"), "asr", "r1", "q8_0", "aaa"), startSample = 0) { measured = it }.collect()
        assertThat(measured!!.openMillis).isEqualTo(2_000)
        assertThat(measured!!.computeMillis).isEqualTo(700)
    }

    @Test
    fun `조각 사이에서 쉰 횟수와 시간을 저장한 시간과 따로 센다`() = runBlocking<Unit> {
        val events = flow {
            emit(EngineEvent.Started(EngineReport("q8_0", "가짜", "설정", "CPU")))
            for (second in 1..4) {
                emit(EngineEvent.Chunk(Unit, ResumePoint(second * 16_000L), Placement(ComputeDevice.CPU, 0.0)))
                emit(EngineEvent.Step(second * 16_000L))
            }
            emit(EngineEvent.Finished)
        }
        var measured: EngineMeasurement? = null
        EngineMeter(Probe).measure(events, VerifiedModel(File("m"), "asr", "r1", "q8_0", "aaa"), startSample = 0) { measured = it }.collect {
            Probe.clock += when {
                it is EngineEvent.Chunk -> 2_000 // 저장이 오래 걸려도 쉰 것이 아니다.
                it is EngineEvent.Step && it.reachedSample == 16_000L -> 30_000
                it is EngineEvent.Step && it.reachedSample == 48_000L -> 12_000
                it is EngineEvent.Step -> 5 // 쉬지 않고 진행률만 적었다.
                else -> 0
            }
        }
        assertThat(measured!!.rests).isEqualTo(Rests(count = 2, millis = 42_000))
        assertThat(measured!!.restMillis).isEqualTo(4 * 2_000 + 42_000 + 2 * 5)
        assertThat(measured!!.computeMillis).isEqualTo(0)
    }

    @Test
    fun `쉰 횟수를 세지 않던 판이 남긴 값도 읽는다`() {
        val now = EngineMeasurement(
            "asr", "r1", "aaa", null, "q8_0", "가짜", "설정", "CPU", ComputeDevice.CPU, emptyMap(), 0.0, null,
            openMillis = 1, computeMillis = 2, restMillis = 3, audioMillis = 4, peakMemoryBytes = 5, thermalBefore = 0, thermalAfter = 2,
            finishedAtMillis = 6, rests = Rests(1, 3),
        )
        val old = Json.encodeToJsonElement(now).jsonObject.filterKeys { it != "rests" }
        assertThat(Json.decodeFromJsonElement<EngineMeasurement>(JsonObject(old))).isEqualTo(now.copy(rests = null))
    }
}
