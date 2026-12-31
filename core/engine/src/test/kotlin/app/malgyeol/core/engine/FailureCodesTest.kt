package app.malgyeol.core.engine

import android.app.ApplicationExitInfo
import app.malgyeol.core.engine.host.deviceOf
import app.malgyeol.core.engine.host.placementOf
import app.malgyeol.core.inference.ComputeDevice
import app.malgyeol.core.inference.EngineFailure
import app.malgyeol.core.inference.Placement
import com.google.common.truth.Truth.assertThat
import java.io.File
import org.junit.Test

class FailureCodesTest {
    /** 헤더의 숫자와 여기 적은 숫자가 갈라지면 걸린다. */
    @Test
    fun `헤더의 상태 코드를 빠짐없이 옮긴다`() {
        val asr = codes("asr/include/malgyeol_asr.h", "MG_ASR_")
        assertThat(asr.getValue("CANCELLED")).isEqualTo(ASR_CANCELLED)
        assertThat(asrFailure(asr.getValue("BAD_MODEL"), Phase.OPENING_MODEL)).isEqualTo(EngineFailure.MODEL_UNUSABLE)
        assertThat(asrFailure(asr.getValue("BACKEND_UNAVAILABLE"), Phase.OPENING_MODEL)).isEqualTo(EngineFailure.DEVICE_UNAVAILABLE)
        assertThat(asrFailure(asr.getValue("UNSUPPORTED_AUDIO"), Phase.RUNNING)).isEqualTo(EngineFailure.AUDIO_UNREADABLE)
        assertThat(asrFailure(asr.getValue("OUT_OF_MEMORY"), Phase.RUNNING)).isEqualTo(EngineFailure.OUT_OF_MEMORY)
        assertThat(asrFailure(asr.getValue("INFERENCE_FAILED"), Phase.RUNNING)).isEqualTo(EngineFailure.INFERENCE_FAILED)
        assertThat(asr.getValue("ENCODER_FAILED")).isEqualTo(ASR_ENCODER_FAILED)
        assertThat(asrFailure(asr.getValue("UNSAFE_PRECISION"), Phase.OPENING_MODEL)).isEqualTo(EngineFailure.PRECISION_UNSAFE)

        val diar = codes("diar/include/malgyeol_diar.h", "MG_DIAR_")
        assertThat(diar.getValue("CANCELLED")).isEqualTo(DIAR_CANCELLED)
        assertThat(diarFailure(diar.getValue("IO_ERROR"))).isEqualTo(EngineFailure.MODEL_UNUSABLE)
        assertThat(diarFailure(diar.getValue("BAD_STATE"))).isEqualTo(EngineFailure.STATE_REJECTED)
        assertThat(diarFailure(diar.getValue("OUT_OF_MEMORY"))).isEqualTo(EngineFailure.OUT_OF_MEMORY)
        assertThat(diarFailure(diar.getValue("INTERNAL_ERROR"))).isEqualTo(EngineFailure.INFERENCE_FAILED)
    }

    @Test
    fun `없는 파일은 모델을 열 때와 소리를 읽을 때를 가른다`() {
        assertThat(asrFailure(11, Phase.OPENING_MODEL)).isEqualTo(EngineFailure.MODEL_MISSING)
        assertThat(asrFailure(11, Phase.RUNNING)).isEqualTo(EngineFailure.AUDIO_UNREADABLE)
    }

    @Test
    fun `메모리 때문에 죽은 것을 가려낸다`() {
        assertThat(isOutOfMemory(ApplicationExitInfo.REASON_LOW_MEMORY, null)).isTrue()
        assertThat(isOutOfMemory(REASON_MEMORY_LIMITER, null)).isTrue()
        assertThat(isOutOfMemory(ApplicationExitInfo.REASON_OTHER, "MemoryLimiter:AnonSwap")).isTrue()
        assertThat(isOutOfMemory(ApplicationExitInfo.REASON_OTHER, "stop user")).isFalse()
        assertThat(isOutOfMemory(ApplicationExitInfo.REASON_CRASH_NATIVE, null)).isFalse()
    }

    @Test
    fun `일부라도 CPU 에서 돌았으면 GPU 라고 하지 않는다`() {
        assertThat(deviceOf(0, 0)).isNull()
        assertThat(deviceOf(10, 0)).isEqualTo(ComputeDevice.CPU)
        assertThat(deviceOf(0, 10)).isEqualTo(ComputeDevice.GPU)
        assertThat(deviceOf(1, 10)).isEqualTo(ComputeDevice.MIXED)
    }

    @Test
    fun `NPU 에서 돈 조각은 연산량을 세지 않고 NPU 라고 적으며, 돌린 것이 없으면 적지 않는다`() {
        // decoder 는 CPU 라 CPU 연산이 늘 있다. 그것만 보고 CPU 라고 하지 않는다.
        assertThat(placementOf(isOnNpu = true, cpuNodes = 10, acceleratorNodes = 0, acceleratorShare = 0.0))
            .isEqualTo(Placement(ComputeDevice.NPU, acceleratorShare = null))
        assertThat(placementOf(isOnNpu = true, cpuNodes = 0, acceleratorNodes = 0, acceleratorShare = 0.0).device).isNull()
        assertThat(placementOf(isOnNpu = false, cpuNodes = 10, acceleratorNodes = 0, acceleratorShare = 0.0))
            .isEqualTo(Placement(ComputeDevice.CPU, acceleratorShare = 0.0))
    }

    @Test
    fun `encoder 의 실패는 NPU 의 실패다`() {
        for (phase in Phase.entries) assertThat(asrFailure(20, phase)).isEqualTo(EngineFailure.NPU_FAILED)
    }

    private fun codes(header: String, prefix: String): Map<String, Int> =
        Regex("""\b$prefix([A-Z_]+)\s*=\s*(\d+)""").findAll(File("../../native/$header").readText())
            .associate { it.groupValues[1] to it.groupValues[2].toInt() }
}
