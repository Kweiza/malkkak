package app.malgyeol.core.inference

import java.io.Closeable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** 연산 장치. 전사와 화자 분리가 서로 다른 것을 고를 수 있다. */
enum class ComputeDevice { CPU, GPU, NPU, MIXED }

/** 엔진이 스스로 밝히는 정체. 결과와 함께 DB 에 남는다. */
data class EngineIdentity(
    val modelId: String,
    val modelRevision: String,
    val precision: String,
    val runtime: String,
    /** 요청한 장치가 아니라 실제로 연산이 돈 장치. 확인하지 못했으면 null 로 두고 추측하지 않는다. */
    val measuredDevice: ComputeDevice?,
)

/** 고를 수 있는 실행 방법. 이 기기에서 실제로 여는 데 성공한 것만 목록에 넣는다. */
data class EngineOption(val id: String, val device: ComputeDevice, val precision: String)

sealed interface EngineAvailability {
    /** 이 앱 판에 엔진이 들어 있지 않다. */
    data object NotIncluded : EngineAvailability

    /** 엔진은 있지만 모델 파일이 없다. */
    data object ModelMissing : EngineAvailability

    data class Ready(val options: List<EngineOption>) : EngineAvailability
}

/** 엔진을 여는 자리. 모델과 장치가 바뀌어도 화면과 처리 흐름은 이 형태만 안다. */
interface EngineProvider<out E : Closeable> {
    val availability: StateFlow<EngineAvailability>

    /** 모델을 올린다. 몇 GB 를 읽을 수 있으므로 취소할 수 있어야 한다. */
    suspend fun open(option: EngineOption): E
}

/**
 * 이어서 할 자리. [engineState] 의 내용은 만든 엔진만 안다.
 *
 * 같은 모델 revision 과 정밀도로 만든 것만 다시 넣는다.
 */
class ResumePoint(val nextChunk: Int, val processedMillis: Long, val engineState: ByteArray?)

/** 엔진이 한 조각을 끝낼 때마다 내놓는 것. 받는 쪽은 [output] 과 [resume] 을 한 트랜잭션에 저장한다. */
class ChunkResult<out T>(val output: T, val resume: ResumePoint)

interface TranscriptionEngine : Closeable {
    val identity: EngineIdentity

    /** 차례로 흘러나온다. 받는 쪽이 취소하면 지금 조각을 버리고 멈춘다. */
    fun transcribe(
        audio: AudioInput,
        request: TranscriptionRequest,
        resumeFrom: ResumePoint? = null,
    ): Flow<ChunkResult<List<RecognizedWord>>>
}

/** @property language null 이면 자동으로 알아낸다. */
data class TranscriptionRequest(val language: String? = "ko", val contextTerms: List<String> = emptyList())

/** 모델이 들은 그대로의 단어. 다듬은 글은 여기 넣지 않는다. */
data class RecognizedWord(
    val text: String,
    val startMillis: Long,
    val endMillis: Long,
    /** 모델이 주지 않으면 null. */
    val confidence: Float?,
    val timing: Timing,
) {
    enum class Timing { MODEL, ALIGNER, INTERPOLATED }
}

interface DiarizationEngine : Closeable {
    val identity: EngineIdentity

    /** 화자 칸 번호는 녹음 전체에서 같은 사람을 가리켜야 한다. 그 책임은 엔진에 있다. */
    fun diarize(audio: AudioInput, resumeFrom: ResumePoint? = null): Flow<ChunkResult<SpeakerActivity>>
}

/**
 * 프레임마다 각 화자가 말하고 있을 확률.
 *
 * 합이 1 이 아니다. 둘이 함께 말하면 둘 다 높다. [probabilities] 는 `[프레임][화자]` 순서다.
 */
class SpeakerActivity(
    val startMicros: Long,
    val frameMicros: Long,
    val speakerCount: Int,
    val probabilities: FloatArray,
) {
    init {
        require(speakerCount > 0 && probabilities.size % speakerCount == 0) {
            "확률 ${probabilities.size}개가 화자 ${speakerCount}명으로 나누어지지 않는다"
        }
    }

    val frameCount: Int get() = probabilities.size / speakerCount

    fun probability(frame: Int, speaker: Int): Float = probabilities[frame * speakerCount + speaker]
}
