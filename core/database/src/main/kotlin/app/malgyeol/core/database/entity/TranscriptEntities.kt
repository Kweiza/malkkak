package app.malgyeol.core.database.entity

import androidx.room3.ColumnInfo
import androidx.room3.Embedded
import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.Index
import androidx.room3.PrimaryKey
import app.malgyeol.core.database.model.EditSource
import app.malgyeol.core.database.model.RunStage
import app.malgyeol.core.database.model.RunState
import app.malgyeol.core.database.model.WordTimeSource

/** 결과를 만든 모델과 실행 환경. 어떤 숫자가 어디서 나왔는지 나중에 되짚을 수 있어야 한다. */
data class EngineStamp(
    @ColumnInfo(name = "model_id") val modelId: String,
    @ColumnInfo(name = "model_revision") val modelRevision: String,
    val precision: String,
    val runtime: String,
    /** 실제로 연산이 돈 장치. 요청한 장치가 아니라 엔진이 보고한 값만 적는다. */
    val backend: String,
)

/** 처리 한 번. 전사와 화자 분리는 따로 돌고 따로 이어서 할 수 있으므로 행도 따로다. */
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
    indices = [Index("recording_id", "stage")],
)
data class ProcessingRunEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "recording_id") val recordingId: String,
    val stage: RunStage,
    val state: RunState,
    @Embedded(prefix = "engine_") val engine: EngineStamp,
    val language: String?,
    @ColumnInfo(name = "processed_ms") val processedMillis: Long = 0,
    @ColumnInfo(name = "total_ms") val totalMillis: Long,
    @ColumnInfo(name = "error_code") val errorCode: String? = null,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)

/**
 * 이어서 할 자리. 처리마다 마지막 것 하나만 둔다.
 *
 * [processedMillis] 까지의 결과와 같은 트랜잭션에서 바뀐다. [engineState] 는 화자 캐시처럼
 * 엔진이 다음 조각으로 넘겨야 하는 값이고, 내용은 엔진만 안다.
 */
@Entity(
    tableName = "processing_checkpoints",
    foreignKeys = [
        ForeignKey(
            entity = ProcessingRunEntity::class,
            parentColumns = ["id"],
            childColumns = ["run_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class CheckpointEntity(
    @PrimaryKey @ColumnInfo(name = "run_id") val runId: Long,
    @ColumnInfo(name = "next_chunk") val nextChunk: Int,
    @ColumnInfo(name = "processed_ms") val processedMillis: Long,
    @ColumnInfo(name = "engine_state") val engineState: ByteArray?,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)

/** 모델이 낸 단어 그대로. 한번 들어가면 고치지 않는다. 사람이 고친 글은 [UtteranceEntity] 에만 있다. */
@Entity(
    tableName = "words",
    foreignKeys = [
        ForeignKey(
            entity = ProcessingRunEntity::class,
            parentColumns = ["id"],
            childColumns = ["run_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("run_id", "ordinal", unique = true)],
)
data class WordEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "run_id") val runId: Long,
    val ordinal: Int,
    @ColumnInfo(name = "start_ms") val startMillis: Long,
    @ColumnInfo(name = "end_ms") val endMillis: Long,
    val text: String,
    /** 모델이 주지 않으면 null. 지어내지 않는다. */
    val confidence: Float?,
    @ColumnInfo(name = "time_source") val timeSource: WordTimeSource,
)

/**
 * 화자 분리 모델의 프레임별 확률. 조각마다 한 행이다.
 *
 * [probabilities] 는 float32 리틀엔디언이고 `[프레임][화자]` 순서다. 크기는 frameCount * speakerCount * 4.
 */
@Entity(
    tableName = "speaker_activity",
    primaryKeys = ["run_id", "chunk"],
    foreignKeys = [
        ForeignKey(
            entity = ProcessingRunEntity::class,
            parentColumns = ["id"],
            childColumns = ["run_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class SpeakerActivityEntity(
    @ColumnInfo(name = "run_id") val runId: Long,
    val chunk: Int,
    @ColumnInfo(name = "start_us") val startMicros: Long,
    @ColumnInfo(name = "frame_us") val frameMicros: Long,
    @ColumnInfo(name = "frame_count") val frameCount: Int,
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
    @ColumnInfo(name = "run_id") val runId: Long,
    /** 모델 출력의 화자 칸 번호. */
    val slot: Int,
    /** 사용자가 붙인 이름. 없으면 화면이 「화자 N」으로 보여 준다. */
    val name: String? = null,
    @ColumnInfo(name = "merged_into") val mergedInto: Long? = null,
)

/** 단어 구간에서 화자마다 쌓인 확률. 화자를 정한 근거이고, 다시 정할 때도 쓴다. */
@Entity(
    tableName = "word_speakers",
    primaryKeys = ["word_id", "speaker_id"],
    foreignKeys = [
        ForeignKey(
            entity = WordEntity::class,
            parentColumns = ["id"],
            childColumns = ["word_id"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = SpeakerEntity::class,
            parentColumns = ["id"],
            childColumns = ["speaker_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("speaker_id")],
)
data class WordSpeakerEntity(
    @ColumnInfo(name = "word_id") val wordId: Long,
    @ColumnInfo(name = "speaker_id") val speakerId: Long,
    val probability: Float,
    @ColumnInfo(name = "overlap_ms") val overlapMillis: Long,
)

/**
 * 화면에 보이는 발화 한 덩어리. 사람이 고치는 것은 여기뿐이다.
 *
 * 원문은 [firstWord]..[lastWord] 순번의 [WordEntity] 를 이어 붙인 것이라 따로 적지 않는다.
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
    @ColumnInfo(name = "first_word") val firstWord: Int,
    @ColumnInfo(name = "last_word") val lastWord: Int,
    @ColumnInfo(name = "start_ms") val startMillis: Long,
    @ColumnInfo(name = "end_ms") val endMillis: Long,
    /** null 이면 화자가 불확실하다. 억지로 정하지 않는다. */
    @ColumnInfo(name = "speaker_id") val speakerId: Long?,
    @ColumnInfo(name = "is_overlapped") val isOverlapped: Boolean = false,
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
