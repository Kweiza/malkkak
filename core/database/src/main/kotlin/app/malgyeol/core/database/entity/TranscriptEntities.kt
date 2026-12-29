package app.malgyeol.core.database.entity

import androidx.room3.ColumnInfo
import androidx.room3.Embedded
import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.Index
import androidx.room3.PrimaryKey
import app.malgyeol.core.database.model.EditSource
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
    @ColumnInfo(name = "requested_device") val requestedDevice: ComputeDevice? = null,
    /** 모델을 열기 전에는 null. */
    @Embedded(prefix = "engine_") val engine: EngineStamp? = null,
    /**
     * 연산이 실제로 돈 장치. 끝까지 간 뒤에만 안다. 이어서 했으면 마지막으로 돌린 구간의 값이다.
     * 요청한 장치를 여기에 옮겨 적지 않는다.
     */
    @ColumnInfo(name = "used_device") val usedDevice: ComputeDevice? = null,
    /** 행렬곱 연산량 가운데 가속기의 몫, 0~1. */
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
)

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

/** 녹음 안의 화자. 합치면 [mergedInto] 만 채우고 원래 행은 남겨 되돌릴 수 있게 한다. */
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
    /** 화자 분리 처리의 id. */
    @ColumnInfo(name = "run_id") val runId: Long,
    /** 모델 출력의 화자 칸 번호. */
    val slot: Int,
    /** 사용자가 붙인 이름. 없으면 화면이 「화자 N」으로 보여 준다. */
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

/**
 * 화면에 보이는 발화 한 덩어리. 화자를 정한 뒤에 생기고, 사람이 고치는 것은 여기뿐이다.
 *
 * 원문은 [firstWord]..[lastWord] 의 [WordEntity] 를 이어 붙인 것이거나, 시각을 맞추지 못한 [piece] 의
 * 글이다. 둘 가운데 하나만 있다.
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
    ],
    indices = [Index("run_id", "start_ms"), Index("speaker_id")],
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
    /** null 이면 정할 근거가 없었다. 억지로 정하지 않는다. */
    @ColumnInfo(name = "speaker_id") val speakerId: Long?,
    /** 고친 글. null 이면 고친 적이 없어 원문을 보여 준다. */
    @ColumnInfo(name = "edited_text") val editedText: String? = null,
)

/** 고친 기록. 되돌리기와 「누가 고쳤나」(사람, 용어 사전)를 위해 남긴다. */
@Entity(
    tableName = "utterance_edits",
    foreignKeys = [
        ForeignKey(
            entity = UtteranceEntity::class,
            parentColumns = ["id"],
            childColumns = ["utterance_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("utterance_id", "created_at")],
)
data class UtteranceEditEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "utterance_id") val utteranceId: Long,
    /** 고치기 전 글. null 이면 그때까지 원문이었다. */
    @ColumnInfo(name = "previous_text") val previousText: String?,
    /** 고친 뒤 글. null 이면 원문으로 되돌렸다. */
    @ColumnInfo(name = "new_text") val newText: String?,
    val source: EditSource,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)
