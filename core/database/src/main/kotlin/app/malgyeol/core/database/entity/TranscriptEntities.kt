package app.malgyeol.core.database.entity

import androidx.room3.ColumnInfo
import androidx.room3.Embedded
import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.Index
import androidx.room3.PrimaryKey
import app.malgyeol.core.database.model.PauseReason
import app.malgyeol.core.database.model.RunStage
import app.malgyeol.core.database.model.RunState
import app.malgyeol.core.database.model.WordTimeSource
import app.malgyeol.core.inference.ComputeDevice
import app.malgyeol.core.inference.EngineFailure
import app.malgyeol.core.inference.TranscriptStyle

/**
 * 결과를 만든 모델과 엔진. 모델을 연 뒤에 적는다.
 *
 * 이어서 할 때 여기 적힌 것이 하나라도 다르면 앞의 결과에 이어 붙이지 않고 처음부터 다시 한다.
 */
data class EngineStamp(
    @ColumnInfo(name = "model_id") val modelId: String,
    @ColumnInfo(name = "model_revision") val modelRevision: String,
    @ColumnInfo(name = "model_sha256") val modelSha256: String,
    /** 엔진이 모델 파일에서 읽어 알려 준 값. */
    val precision: String,
    val runtime: String,
    /** 결과를 바꾸는 엔진 설정. */
    val settings: String,
    @ColumnInfo(name = "device_name") val deviceName: String,
)

/** 확인을 마친 모델 하나. */
data class ModelStamp(val id: String, val revision: String, val sha256: String)

/**
 * 녹음 하나의 처리 단계 하나. 대기열의 원본이기도 하다.
 *
 * 전사와 화자 분리는 따로 돌고 따로 이어서 하므로 행도 따로다. 먼저 할 단계의 id 가 더 작다.
 */
@Entity(
    tableName = "processing_runs",
    foreignKeys = [
        ForeignKey(
            entity = RecordingEntity::class,
            parentColumns = ["id"],
            childColumns = ["recording_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("recording_id", "stage", unique = true), Index("state")],
)
data class ProcessingRunEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "recording_id") val recordingId: String,
    val stage: RunStage,
    val state: RunState = RunState.QUEUED,
    /** 전사에만 있다. null 이면 자동으로 알아낸다. */
    val language: String? = null,
    /** 전사에만 있다. */
    val style: TranscriptStyle? = null,
    /** 전사에만 있다. 받아 적을 때 자주 쓰는 단어를 쓰기로 했다. 무엇을 썼는지는 [RunWordsEntity] 에 있다. */
    @ColumnInfo(name = "uses_words", defaultValue = "1") val usesWords: Boolean = true,
    /** 전사에만 있다. 글이 빠진 자리를 다시 듣기로 했다. */
    @ColumnInfo(name = "rehears_missed", defaultValue = "0") val rehearsMissed: Boolean = false,
    /** 모델을 열기 전에는 null. */
    @Embedded(prefix = "engine_") val engine: EngineStamp? = null,
    /** NPU 로 연 적이 있으면 거기에 올린 모델. 그 뒤에 CPU 로 다시 열어도 남는다. */
    @Embedded(prefix = "npu_model_") val npuModel: ModelStamp? = null,
    /** NPU 가 이어서 실패한 횟수. NPU 가 만든 조각을 저장하면 0 으로 돌아간다. */
    @ColumnInfo(name = "npu_failures", defaultValue = "0") val npuFailures: Int = 0,
    /**
     * 연산이 실제로 돈 장치. [processedSamples] 까지의 조각들이 알린 것을 합친 값이고 그것과 함께 바뀐다. 모르는 조각이 있으면 null.
     * 고른 장치를 여기에 옮겨 적지 않는다. 구간마다의 장치는 [TranscriptPieceEntity.device] 에 있다.
     */
    @ColumnInfo(name = "used_device") val usedDevice: ComputeDevice? = null,
    /** 행렬곱 연산량 가운데 가속기의 몫, 0~1. 조각마다의 몫을 소리 길이로 무게를 두어 평균 냈다. NPU 가 끼었으면 몫을 몰라 null. */
    @ColumnInfo(name = "accelerator_share") val acceleratorShare: Double? = null,
    /** 저장을 마친 자리. 16kHz 표본 수이고, 이어서 할 때 여기서 시작한다. */
    @ColumnInfo(name = "processed_samples") val processedSamples: Long = 0,
    /** 소리를 준비하기 전에는 0. */
    @ColumnInfo(name = "total_samples") val totalSamples: Long = 0,
    @ColumnInfo(name = "pause_reason") val pauseReason: PauseReason? = null,
    @ColumnInfo(name = "error_code") val errorCode: EngineFailure? = null,
    @ColumnInfo(name = "error_detail") val errorDetail: String? = null,
    /** 마지막으로 결과를 저장한 뒤 시작만 한 횟수. 여러 번 헛돌면 저절로 다시 시작하지 않는다. */
    @ColumnInfo(name = "idle_starts") val idleStarts: Int = 0,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)

/**
 * 엔진이 다음 조각으로 넘겨야 하는 값(화자 분리의 화자 캐시, 약 2MB). 내용은 엔진만 안다.
 *
 * [ProcessingRunEntity.processedSamples] 와 같은 트랜잭션에서 바뀐다. 단계가 끝나면 지운다.
 */
@Entity(
    tableName = "engine_states",
    foreignKeys = [
        ForeignKey(
            entity = ProcessingRunEntity::class,
            parentColumns = ["id"],
            childColumns = ["run_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
class EngineStateEntity(
    @PrimaryKey @ColumnInfo(name = "run_id") val runId: Long,
    val state: ByteArray,
)

/**
 * 전사를 시작할 때의 단어장. 도중에 단어장을 고쳐도 끝까지 이것을 쓴다. 단계가 끝나면 지운다.
 *
 * [words] 는 [app.malgyeol.core.inference.toLines] 의 꼴이다.
 */
@Entity(
    tableName = "run_words",
    foreignKeys = [
        ForeignKey(
            entity = ProcessingRunEntity::class,
            parentColumns = ["id"],
            childColumns = ["run_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class RunWordsEntity(@PrimaryKey @ColumnInfo(name = "run_id") val runId: Long, val words: String)

/**
 * 전사 엔진이 받아 적은 구간. 이어 붙이면 소리를 빈틈없이 덮는다. 글은 모델이 낸 그대로이고 고치지 않는다.
 *
 * 시각을 맞추지 못한 구간은 [WordEntity] 가 하나도 없다. 그런 글도 여기 남으므로 사라지지 않는다.
 */
@Entity(
    tableName = "transcript_pieces",
    primaryKeys = ["run_id", "ordinal"],
    foreignKeys = [
        ForeignKey(
            entity = ProcessingRunEntity::class,
            parentColumns = ["id"],
            childColumns = ["run_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class TranscriptPieceEntity(
    @ColumnInfo(name = "run_id") val runId: Long,
    val ordinal: Int,
    @ColumnInfo(name = "begin_sample") val beginSample: Long,
    @ColumnInfo(name = "end_sample") val endSample: Long,
    val text: String,
    /** 전사하지 못한 구간. 글이 비어 있다. */
    @ColumnInfo(name = "is_failed") val isFailed: Boolean,
    /** 이 구간의 연산이 실제로 돈 장치. 구간마다 적지 않던 DB 5 까지의 앱이 만들었거나, 너무 짧아 계산할 것이 없었으면 null. */
    val device: ComputeDevice? = null,
    /** 행렬곱 연산량 가운데 가속기의 몫, 0~1. [device] 를 모르거나 NPU 이면 null. */
    @ColumnInfo(name = "accelerator_share") val acceleratorShare: Double? = null,
)

/** 모델이 낸 단어 그대로. 한번 들어가면 고치지 않는다. 사람이 고친 글은 [UtteranceEntity] 에만 있다. */
@Entity(
    tableName = "words",
    primaryKeys = ["run_id", "ordinal"],
    foreignKeys = [
        ForeignKey(
            entity = TranscriptPieceEntity::class,
            parentColumns = ["run_id", "ordinal"],
            childColumns = ["run_id", "piece"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("run_id", "piece")],
)
data class WordEntity(
    @ColumnInfo(name = "run_id") val runId: Long,
    /** 전사 전체에서의 순번. */
    val ordinal: Int,
    val piece: Int,
    @ColumnInfo(name = "start_ms") val startMillis: Long,
    @ColumnInfo(name = "end_ms") val endMillis: Long,
    val text: String,
    @ColumnInfo(name = "time_source") val timeSource: WordTimeSource,
    /** 처음 들을 때 빠져서 다시 들어 되찾았다. */
    @ColumnInfo(name = "is_recovered", defaultValue = "0") val isRecovered: Boolean = false,
)

/**
 * 엔진이 자주 쓰는 단어로 바꿔 적은 자리. [WordEntity] 와 구간의 글에는 바꾼 말이 들어 있고, 원래 들린 말은 여기에만 있다.
 *
 * 엔진이 낸 그대로이고 고치지 않는다. 사람이 되돌린 것은 발화의 교정에 적는다. 단어장을 나중에 고치거나 지워도 남도록
 * 단어를 글로 적어 둔다.
 */
@Entity(
    tableName = "word_changes",
    primaryKeys = ["run_id", "ordinal"],
    foreignKeys = [
        ForeignKey(
            entity = TranscriptPieceEntity::class,
            parentColumns = ["run_id", "ordinal"],
            childColumns = ["run_id", "piece"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("run_id", "piece")],
)
data class WordChangeEntity(
    @ColumnInfo(name = "run_id") val runId: Long,
    /** 전사 전체에서의 순번. */
    val ordinal: Int,
    val piece: Int,
    /** 구간의 글에서의 자리. 끝은 넣지 않는다. */
    @ColumnInfo(name = "text_start") val textStart: Int,
    @ColumnInfo(name = "text_end") val textEnd: Int,
    /** 바뀐 말의 첫 단어와 마지막 단어의 [WordEntity.ordinal]. 시각을 맞추지 못한 구간이면 null. */
    @ColumnInfo(name = "first_word") val firstWord: Int?,
    @ColumnInfo(name = "last_word") val lastWord: Int?,
    /** 등록한 단어. */
    val word: String,
    val original: String,
    @ColumnInfo(name = "score_gap") val scoreGap: Float,
)

/** 이어진 단어를 화면에 보이는 글로. */
internal fun List<WordEntity>.toText(): String = joinToString(" ") { it.text }

/**
 * 화자 분리 모델의 프레임별 확률. 조각마다 한 행이고 처음부터 빈틈없이 이어진다.
 *
 * [probabilities] 는 float32 리틀엔디언이고 `[프레임][화자]` 순서다. 화자를 다시 정할 때 쓴다.
 */
@Entity(
    tableName = "speaker_activity",
    primaryKeys = ["run_id", "first_frame"],
    foreignKeys = [
        ForeignKey(
            entity = ProcessingRunEntity::class,
            parentColumns = ["id"],
            childColumns = ["run_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
class SpeakerActivityEntity(
    @ColumnInfo(name = "run_id") val runId: Long,
    @ColumnInfo(name = "first_frame") val firstFrame: Long,
    @ColumnInfo(name = "frame_us") val frameMicros: Int,
    @ColumnInfo(name = "speaker_count") val speakerCount: Int,
    val probabilities: ByteArray,
)

/**
 * 녹음 안의 화자. 합치면 [SpeakerLabel.mergedInto] 만 채우고 원래 행은 남겨 되돌릴 수 있게 한다.
 *
 * 화면의 「화자 N」은 id 순서다. 모델이 찾은 화자가 칸 번호 순서로 먼저 들어가고 사람이 나눠 만든 화자가 뒤에 온다.
 */
@Entity(
    tableName = "speakers",
    foreignKeys = [
        ForeignKey(
            entity = ProcessingRunEntity::class,
            parentColumns = ["id"],
            childColumns = ["run_id"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = SpeakerEntity::class,
            parentColumns = ["id"],
            childColumns = ["merged_into"],
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
    indices = [Index("run_id", "slot", unique = true), Index("merged_into")],
)
data class SpeakerEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** 화자 분리 처리의 id. 화자를 나누지 않기로 한 녹음에서 사람이 만든 화자만 전사 처리의 id 다. */
    @ColumnInfo(name = "run_id") val runId: Long,
    /** 모델 출력의 화자 칸 번호. 사람이 나눠 만든 화자는 null 이다. */
    val slot: Int?,
    @Embedded val label: SpeakerLabel = SpeakerLabel(),
)

/** 사람이 화자에게 정해 준 것. */
data class SpeakerLabel(
    /** 없으면 화면이 「화자 N」으로 보여 준다. */
    val name: String? = null,
    @ColumnInfo(name = "merged_into") val mergedInto: Long? = null,
)

/** 단어마다 정한 화자. 단어 하나에 한 행뿐이라 한 단어가 두 사람에게 붙을 수 없다. */
@Entity(
    tableName = "word_speakers",
    primaryKeys = ["run_id", "word"],
    foreignKeys = [
        ForeignKey(
            entity = WordEntity::class,
            parentColumns = ["run_id", "ordinal"],
            childColumns = ["run_id", "word"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = SpeakerEntity::class,
            parentColumns = ["id"],
            childColumns = ["speaker_id"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = SpeakerEntity::class,
            parentColumns = ["id"],
            childColumns = ["other_speaker_id"],
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
    indices = [Index("speaker_id"), Index("other_speaker_id")],
)
data class WordSpeakerEntity(
    /** 전사 처리의 id. */
    @ColumnInfo(name = "run_id") val runId: Long,
    val word: Int,
    /** null 이면 정할 근거가 없었다. */
    @ColumnInfo(name = "speaker_id") val speakerId: Long?,
    val confidence: Float,
    /** 근거가 약하다. 확정된 화자처럼 보여 주지 않는다. */
    @ColumnInfo(name = "is_uncertain") val isUncertain: Boolean,
    @ColumnInfo(name = "is_overlapped") val isOverlapped: Boolean,
    /** 겹쳤을 때 함께 말한 사람. */
    @ColumnInfo(name = "other_speaker_id") val otherSpeakerId: Long?,
)

/** 사람이 고치거나 자주 쓰는 단어로 바꾸며 발화 하나에 덧쓴 것. 모델이 낸 것은 그대로 두고 여기에만 적는다. */
data class Correction(
    /** null 이면 원문 그대로다. 빈 글이면 지운 발화다. */
    val text: String? = null,
    /** 화자를 사람이 정했다. */
    @ColumnInfo(name = "speaker_set", defaultValue = "0") val isSpeakerSet: Boolean = false,
    /** [isSpeakerSet] 일 때만 뜻이 있다. null 이면 사람이 「화자 모름」으로 두었다. */
    @ColumnInfo(name = "speaker_id") val speakerId: Long? = null,
)

/**
 * 화면에 보이는 발화 한 덩어리. 화자를 정한 뒤에 생긴다.
 *
 * [originalText] 는 [firstWord]..[lastWord] 의 [WordEntity] 를 이어 붙인 것이거나, 시각을 맞추지 못한 [piece] 의
 * 글이다. 둘 가운데 하나만 있다. 처리가 넣은 행의 [correction] 말고는 고치지 않는다.
 * 사람이 발화를 둘로 나누면 [splitFrom] 이 원래 발화인 행이 둘 생기고, 원래 행은 남은 채 보이지 않게 된다.
 */
@Entity(
    tableName = "utterances",
    foreignKeys = [
        ForeignKey(
            entity = ProcessingRunEntity::class,
            parentColumns = ["id"],
            childColumns = ["run_id"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = SpeakerEntity::class,
            parentColumns = ["id"],
            childColumns = ["speaker_id"],
            onDelete = ForeignKey.SET_NULL,
        ),
        ForeignKey(
            entity = SpeakerEntity::class,
            parentColumns = ["id"],
            childColumns = ["edited_speaker_id"],
            onDelete = ForeignKey.SET_NULL,
        ),
        ForeignKey(
            entity = UtteranceEntity::class,
            parentColumns = ["id"],
            childColumns = ["split_from"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("run_id", "start_ms"), Index("speaker_id"), Index("edited_speaker_id"), Index("split_from")],
)
data class UtteranceEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** 전사 처리의 id. */
    @ColumnInfo(name = "run_id") val runId: Long,
    @ColumnInfo(name = "first_word") val firstWord: Int?,
    @ColumnInfo(name = "last_word") val lastWord: Int?,
    val piece: Int?,
    @ColumnInfo(name = "start_ms") val startMillis: Long,
    @ColumnInfo(name = "end_ms") val endMillis: Long,
    /** 모델이 고른 화자. null 이면 정할 근거가 없었다. 억지로 정하지 않는다. */
    @ColumnInfo(name = "speaker_id") val speakerId: Long?,
    @Embedded(prefix = "edited_") val correction: Correction = Correction(),
    @ColumnInfo(name = "split_from") val splitFrom: Long? = null,
    /**
     * 모델이 받아 적은 그대로의 글. 행을 만들 때 한 번 적는다. 전사하지 못한 구간이면 비어 있다.
     *
     * 단어에서 다시 이을 수 있지만, 모든 녹음의 글을 찾을 때마다 잇기에는 단어가 너무 많다(한 시간에 약 4천 개).
     */
    @ColumnInfo(name = "original_text", defaultValue = "") val originalText: String,
)
