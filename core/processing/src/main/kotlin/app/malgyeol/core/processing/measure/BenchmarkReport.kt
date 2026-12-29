package app.malgyeol.core.processing.measure

import java.time.Instant
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** @property soc 칩 제조사와 이름. */
@Serializable
data class DeviceInfo(
    val manufacturer: String,
    val model: String,
    val soc: String,
    val android: String,
    val apiLevel: Int,
    val cores: Int,
)

/**
 * 벤치마크 한 번의 결과.
 *
 * @property seconds 쓴 소리의 길이.
 * @property diarization 화자 분리 모델이 없으면 null.
 * @property characterErrors 정답이 있는 소리에서만 있다. 화자 분리의 정답은 아무 소리에도 없어 DER 은 칸도 두지 않는다.
 */
data class BenchmarkReport(
    val startedAtMillis: Long,
    val appVersion: String,
    val device: DeviceInfo,
    val isSample: Boolean,
    val seconds: Double,
    val batteryPercentBefore: Int?,
    val batteryPercentAfter: Int?,
    val wasPlugged: Boolean,
    val transcription: EngineMeasurement,
    val diarization: EngineMeasurement?,
    val characterErrors: CharacterErrors?,
) {
    /** 밖으로 내보내는 꼴. 녹음의 번호와 제목, 전사한 글은 없다. 모르는 값은 칸을 두지 않는다. */
    fun toJson(): String = PRETTY.encodeToString(
        JsonObject.serializer(),
        buildJsonObject {
            put("format", "malgyeol-benchmark")
            put("version", 1)
            put("startedAt", Instant.ofEpochMilli(startedAtMillis).toString())
            put("app", appVersion)
            put("device", PRETTY.encodeToJsonElement(device))
            put("audio", buildJsonObject {
                put("source", if (isSample) SAMPLE_SOURCE else "recording")
                put("seconds", seconds)
            })
            put("battery", buildJsonObject {
                batteryPercentBefore?.let { put("percentBefore", it) }
                batteryPercentAfter?.let { put("percentAfter", it) }
                put("plugged", wasPlugged)
            })
            put("transcription", buildJsonObject {
                putMeasurement(transcription)
                characterErrors?.let {
                    put("characterErrorRate", it.rate)
                    put("characterErrors", it.errors)
                    put("referenceCharacters", it.referenceLength)
                }
            })
            diarization?.let { put("diarization", buildJsonObject { putMeasurement(it) }) }
        },
    )

    private fun JsonObjectBuilder.putMeasurement(measurement: EngineMeasurement) {
        val fields: Map<String, JsonElement> = PRETTY.encodeToJsonElement(measurement).jsonObject
        fields.forEach { (name, value) -> put(name, value) }
        measurement.realTimeFactor?.let { put("realTimeFactor", it) }
    }

    private companion object {
        val PRETTY = Json { prettyPrint = true; explicitNulls = false }

        /** bench/asr/make_app_sample.py 가 만든 소리. */
        const val SAMPLE_SOURCE = "FLEURS ko_kr test, CC BY 4.0"
    }
}
