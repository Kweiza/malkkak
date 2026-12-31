package app.malgyeol.core.processing.measure

import app.malgyeol.core.inference.ComputeDevice
import kotlinx.serialization.Serializable

/**
 * 엔진을 한 번 돌리며 얻은 값. 엔진이 알려 준 것과 시계, 커널로 잰 것뿐이고, 모르는 값은 null 이다.
 *
 * 녹음의 번호와 제목, 전사한 글은 넣지 않는다.
 */
@Serializable
data class EngineMeasurement(
    val modelId: String,
    val modelRevision: String,
    val modelSha256: String,
    /** NPU 로 연 적이 있으면 거기에 올린 모델. */
    val npuModel: MeasuredModel?,
    val precision: String,
    val runtime: String,
    val settings: String,
    val deviceName: String,
    /** 연산이 실제로 돈 장치. 새로 돌린 것이 없으면 null. */
    val device: ComputeDevice?,
    /** 장치마다 새로 처리한 소리의 길이. */
    val audioMillisByDevice: Map<ComputeDevice, Long>,
    /** 행렬곱 연산량 가운데 가속기의 몫, 0~1. 조각마다의 몫을 소리 길이로 무게를 두어 평균 냈다. NPU 가 끼었으면 몰라서 null. */
    val acceleratorShare: Double?,
    /** NPU 가 실패해 CPU 로 이었으면 그 까닭. 엔진이 준 코드와 설명이다. */
    val npuFailure: String?,
    /** 엔진 프로세스를 띄우고 모델을 여는 데 걸린 시간. NPU 가 실패해 다시 열었으면 둘을 더한다. */
    val openMillis: Long,
    /** 연 뒤로 마지막 조각까지 엔진이 쓴 시간. 결과를 저장하거나 쉰 시간은 뺀다. */
    val computeMillis: Long,
    /** 조각을 저장하고, 뜨거워서 쉰 시간. 그동안 엔진은 기다렸다. 쉰 것만은 [rests] 에 있다. */
    val restMillis: Long,
    /** 그동안 새로 처리한 소리의 길이. 이어서 했으면 앞부분은 들어가지 않는다. */
    val audioMillis: Long,
    /** 엔진 프로세스가 쥔 물리 메모리(RSS)를 [EngineMeter] 의 간격으로 본 값 가운데 가장 큰 것. */
    val peakMemoryBytes: Long?,
    /** `PowerManager.getCurrentThermalStatus`, 0~6. */
    val thermalBefore: Int,
    val thermalAfter: Int,
    val finishedAtMillis: Long,
    /** [restMillis] 가운데 조각 사이에서 쉰 것. 끊겼다 이었으면 마지막에 이은 뒤의 것만이다. 이것을 세지 않던 판이 잰 값에서는 null. */
    val rests: Rests? = null,
) {
    /** 1초 분량을 처리하는 데 든 초. 1 보다 작으면 실시간보다 빠르다. */
    val realTimeFactor: Double? get() = if (audioMillis > 0) computeMillis.toDouble() / audioMillis else null
}

@Serializable
data class Rests(val count: Int, val millis: Long)

@Serializable
data class MeasuredModel(val id: String, val revision: String, val sha256: String)
