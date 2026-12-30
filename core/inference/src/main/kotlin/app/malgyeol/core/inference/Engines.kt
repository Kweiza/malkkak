package app.malgyeol.core.inference

import kotlinx.coroutines.flow.Flow

/** 연산 장치. 전사와 화자 분리가 서로 다른 것을 쓸 수 있다. 이름이 그대로 저장된다. */
enum class ComputeDevice {
    CPU,
    GPU,

    /** 소리를 알아듣는 encoder 는 NPU, 글을 적는 decoder 와 단어 시각은 CPU 다. 이 폰의 NPU 에서 돌릴 수 있는 것은 encoder 뿐이다. */
    NPU,

    /** 한 결과가 두 가지 넘는 장치에서 나왔다. */
    MIXED,
}

/** 엔진이 모델을 연 뒤에 스스로 밝히는 것. */
data class EngineReport(
    val precision: String,
    val runtime: String,
    /** 결과를 바꾸는 설정. 이어서 하려면 이것도 같아야 한다. */
    val settings: String,
    val deviceName: String,
    /** 모델을 여는 사이에 NPU 를 확인하느라 쓴 시간. 처음 한 번만 들므로 여는 시간으로 치지 않는다. */
    val npuCheckMillis: Long = 0,
)

/**
 * 연산이 실제로 돈 자리. 엔진이 조각마다 알린다. 요청한 장치가 아니다.
 *
 * @property device 일부가 CPU 로 넘어갔으면 [ComputeDevice.MIXED]. 돌린 연산이 없으면 null.
 * @property acceleratorShare 행렬곱 연산량 가운데 가속기의 몫, 0~1. [ComputeDevice.NPU] 는 연산량을 알려 주지 않아 null 이다.
 */
data class Placement(val device: ComputeDevice?, val acceleratorShare: Double?) {
    init {
        require(device != null || acceleratorShare == null) { "장치를 모르면 몫도 모른다" }
    }
}

/**
 * 앞에서 [samples] 만큼을 계산한 자리에, 이어서 [nextSamples] 를 계산한 [next] 를 합친다.
 *
 * 장치가 서로 다르면 [ComputeDevice.MIXED] 이고, 가속기의 몫은 소리의 길이로 무게를 둔 평균이다. 앞을 어디서 계산했는지
 * 모르면 전체도 모른다. [next] 에 장치가 없으면 계산할 것이 없던 조각이라 앞의 것을 그대로 둔다. 한쪽의 몫을 모르면 전체의 몫도 모른다.
 */
fun Placement?.joined(samples: Long, next: Placement, nextSamples: Long): Placement {
    if (samples == 0L) return next
    if (this?.device == null) return Placement(null, null)
    if (next.device == null) return this
    val weight = if (nextSamples > 0) nextSamples.toDouble() / (samples + nextSamples) else 0.0
    val share = acceleratorShare?.let { before -> next.acceleratorShare?.let { before + (it - before) * weight } }
    return Placement(if (device == next.device) device else ComputeDevice.MIXED, share)
}

/**
 * 이어서 할 자리. 표본 수로 적는다. ms 로 바꿨다가 되돌리면 자리가 어긋난다.
 *
 * [engineState] 의 내용은 만든 엔진만 안다. 모델 파일과 [EngineReport.settings] 가 같을 때만 다시 넣는다.
 */
class ResumePoint(val nextSample: Long, val engineState: ByteArray? = null)

/** 엔진이 차례로 내놓는 것: 열림 한 번, 조각과 걸음 여러 번, 끝남 한 번. [NpuFailed] 가 끼면 열림부터 다시 온다. */
sealed interface EngineEvent<out T> {
    /** @property npuEncoder NPU 로 열었으면 거기에 올린 모델. */
    data class Started(val report: EngineReport, val npuEncoder: VerifiedModel? = null) : EngineEvent<Nothing>

    /**
     * 받는 쪽은 셋을 한 트랜잭션에 저장한다. 늦게 몰려 올 수 있으므로 쉬는 자리로 쓰지 않는다. 쉬는 자리는 [Step] 이다.
     *
     * @property placement 이 조각을 계산한 자리. 엔진은 어느 조각 뒤에서든 죽을 수 있어 끝에 따로 알리지 않는다.
     */
    class Chunk<out T>(val output: T, val resume: ResumePoint, val placement: Placement) : EngineEvent<T>

    /**
     * 조각 하나를 풀었다. 그때까지 끝난 [Chunk] 뒤에 온다. 받는 쪽이 붙잡고 있는 동안에는 새 조각을 시작하지 않으므로 여기서 쉰다.
     *
     * @property reachedSample 여기까지 풀었다. 글이 아직 정해지지 않은 조각이 있으면 저장한 자리보다 앞선다. 어림이라 이어 할 자리로 쓰지 않는다.
     */
    class Step(val reachedSample: Long) : EngineEvent<Nothing>

    /** NPU 로 열지 못했거나 도중에 실패했다. 앞의 조각들은 그대로 쓰고, 그 자리부터 CPU 로 다시 연다. */
    class NpuFailed(val cause: EngineException) : EngineEvent<Nothing>

    /** 모델을 메모리에서 내린 뒤에 나온다. */
    data object Finished : EngineEvent<Nothing>
}

enum class TranscriptStyle {
    /** 말한 그대로. 군말과 되풀이를 남긴다. */
    VERBATIM,

    /** 군말과 되풀이를 뺀다. */
    CLEAN,
}

/**
 * @property npuEncoder [device] 가 [ComputeDevice.NPU] 일 때만 있다. [model] 은 그때도 있어야 한다(decoder 를 거기서 읽는다).
 * @property language null 이면 자동으로 알아낸다.
 * @property words 받아 적을 때 알아듣게 할 단어. 이어서 할 때도 앞과 같은 것을 준다. 다르면 [EngineReport.settings] 가 달라진다.
 * @property rehearsMissed 말소리가 있는데 글이 빠진 자리를 다시 듣는다. 되찾은 말은 [RecognizedWord.isRecovered] 다. 이어서 할 때는 [words] 와 같다.
 */
data class TranscriptionRequest(
    val model: VerifiedModel,
    val audio: SpeechAudio,
    val language: String? = "ko",
    val style: TranscriptStyle = TranscriptStyle.VERBATIM,
    val startSample: Long = 0,
    val words: List<ListedWord> = emptyList(),
    val device: ComputeDevice = ComputeDevice.CPU,
    val npuEncoder: VerifiedModel? = null,
    val rehearsMissed: Boolean = false,
) {
    init {
        require((device == ComputeDevice.NPU) == (npuEncoder != null)) { "$device 와 NPU 모델이 맞지 않는다" }
    }
}

/**
 * 받아 적은 구간(35초 이하). 이어 붙이면 소리를 빈틈없이 덮는다.
 *
 * 시각을 맞추지 못한 구간은 [text] 만 있고 [words] 가 비어 있다. 시각을 지어내 채우지 않는다.
 */
data class TranscriptPiece(
    val beginSample: Long,
    val endSample: Long,
    val text: String,
    val words: List<RecognizedWord>,
    /** 모델이 같은 말만 되풀이해 전사하지 못했다. [text] 는 비어 있다. */
    val isFailed: Boolean = false,
    /** 차례대로이고 겹치지 않는다. */
    val changes: List<WordChange> = emptyList(),
)

/**
 * 등록한 단어로 바꿔 적은 자리. [TranscriptPiece.text] 의 [start] 부터 [end] 앞까지이고, 거기에 [original] 을 놓으면
 * 단어를 등록하지 않았을 때의 글이 된다. 조사와 문장부호까지 낱말 단위다.
 *
 * @property word 등록한 단어.
 * @property firstWord [TranscriptPiece.words] 에서의 자리. 시각을 맞추지 못했거나 띄어 쓰지 않는 글이면 null.
 * @property scoreGap 모델이 매긴 두 글의 점수 차이(자연로그). 작을수록 원래 말을 더 믿었다는 뜻이다.
 */
data class WordChange(
    val word: String,
    val original: String,
    val start: Int,
    val end: Int,
    val firstWord: Int?,
    val wordCount: Int,
    val scoreGap: Float,
)

/**
 * 모델이 들은 그대로의 단어. 다듬은 글은 여기 넣지 않는다.
 *
 * @property isRecovered 처음 들을 때 빠져서 다시 들어 되찾았다. 작게 들린 말이라 다른 단어보다 자주 틀린다.
 */
data class RecognizedWord(val text: String, val startMillis: Long, val endMillis: Long, val isRecovered: Boolean = false)

data class DiarizationRequest(
    val model: VerifiedModel,
    val audio: SpeechAudio,
    val resumeFrom: ResumePoint = ResumePoint(0),
)

/**
 * 프레임마다 각 화자가 말하고 있을 확률.
 *
 * 합이 1 이 아니다. 둘이 함께 말하면 둘 다 높다. [probabilities] 는 `[프레임][화자]` 순서다.
 */
class SpeakerActivity(
    val firstFrame: Long,
    val frameMicros: Int,
    val speakerCount: Int,
    val probabilities: FloatArray,
) {
    init {
        require(speakerCount > 0 && probabilities.size % speakerCount == 0) {
            "확률 ${probabilities.size}개가 화자 ${speakerCount}명으로 나누어지지 않는다"
        }
    }

    val frameCount: Int get() = probabilities.size / speakerCount
}

/**
 * 흐름을 모으기 시작하면 모델을 열고, 끝나거나 취소되면 닫는다. 그래서 두 엔진을 차례로 모으면
 * 두 모델이 함께 메모리에 있는 때가 없다.
 *
 * 실패하면 [EngineException] 으로 끝난다. 취소하면 하던 조각을 버리고, 엔진이 멈춘 뒤에 돌아온다.
 */
interface TranscriptionEngine {
    fun transcribe(request: TranscriptionRequest): Flow<EngineEvent<List<TranscriptPiece>>>
}

interface DiarizationEngine {
    /** 화자 칸 번호는 녹음 전체에서 같은 사람을 가리킨다. 그 책임은 엔진에 있다. */
    fun diarize(request: DiarizationRequest): Flow<EngineEvent<SpeakerActivity>>
}
