package app.malgyeol.core.modelmanager.catalog

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json

/** 모델이 하는 일. 한 가지 일에 모델이 여럿일 수 있다. */
enum class ModelTask {
    TRANSCRIPTION,

    /** 전사의 앞부분을 NPU 에서 돌려 빠르게 한다. 혼자서는 전사하지 못한다. */
    NPU_ENCODER,
    DIARIZATION,
}

/**
 * 이 앱이 아는 모델. 어느 파일인지는 목록(`catalog.json`)이 정한다.
 *
 * @property isRetired 이 앱이 이제 어느 휴대폰에서도 쓰지 않는다. 쓸 수 있는지는 휴대폰에도 달려 있어 [ModelSpec.isUsable] 로 본다
 * @property isOptional 없어도 할 수 있는 일은 같다. 없다고 모자란 것으로 치지 않고, 권할 때는 빼고 받을 수 있게 한다
 */
@Serializable
enum class ModelId(val key: String, val task: ModelTask, val isRetired: Boolean = false, val isOptional: Boolean = false) {
    /**
     * S24 Ultra 에서 돌릴 길이 없다. GPU 에서는 비울 수 없는 메모리를 4.3GB 잡아 다른 앱이 무더기로 끝나고 엔진도 커널 OOM 으로
     * 죽었다. CPU 에서는 ggml 이 F32 로 올려 약 13GB 를 쓴다(docs/ACCURACY_REPORT.md 「S24 Ultra 실측」).
     */
    @SerialName("asr-f16") ASR_F16("asr-f16", ModelTask.TRANSCRIPTION, isRetired = true),
    @SerialName("asr-q8_0") ASR_Q8("asr-q8_0", ModelTask.TRANSCRIPTION),
    @SerialName("asr-npu-w8") NPU_ENCODER("asr-npu-w8", ModelTask.NPU_ENCODER, isOptional = true),
    @SerialName("diar-bf16") DIARIZATION("diar-bf16", ModelTask.DIARIZATION),
}

/** 기본으로 쓸 전사 모델. 근거는 docs/ACCURACY_REPORT.md 의 「S24 Ultra 실측」. 엔진에 내주는 차례가 이 값을 따른다. */
val DEFAULT_TRANSCRIPTION_MODEL = ModelId.ASR_Q8

/**
 * 내용까지 고정한 파일. 블록마다 해시가 있어 틀린 자리만 다시 채울 수 있다.
 *
 * @property blocks 블록 해시(16진수 64글자)를 이어 붙인 것
 */
@Serializable
data class PinnedFile(val name: String, val size: Long, val sha256: String, val blockSize: Int, val blocks: String) {
    val blockCount: Int get() = ((size + blockSize - 1) / blockSize).toInt()

    init {
        require(size > 0 && blockSize > 0 && blocks.length == blockCount * HASH_LENGTH) { "블록 해시의 수가 크기와 맞지 않는다: $name" }
    }

    fun blockStart(block: Int): Long = block.toLong() * blockSize

    fun blockLength(block: Int): Int = minOf(blockSize.toLong(), size - blockStart(block)).toInt()

    fun blockHash(block: Int): String = blocks.substring(block * HASH_LENGTH, (block + 1) * HASH_LENGTH)

    private companion object {
        const val HASH_LENGTH = 64
    }
}

/** 공개 배포본이 없는 모델을 공식 파일에서 만들어 내는 법. [name], [size] 는 공식 파일의 것이다. */
@Serializable
data class Recipe(val name: String, val size: Long, val sha256: String, val steps: String)

/** 디스크에 나누어 두는 파일 하나. */
@Serializable
data class FilePart(val name: String, val size: Long)

/**
 * 설치할 수 있는 모델 하나.
 *
 * @property file 엔진이 읽는 파일. [parts] 가 있으면 그것들을 차례로 이어 붙인 것이다
 * @property parts 엔진이 여러 파일로 나눠 읽는 모델에만 있다. 설치하면서 이 차례와 크기대로 나눈다
 * @property soc 이 칩에서만 도는 모델이면 그 이름(`Build.SOC_MODEL`)
 * @property isMeasured 거짓이면 그 칩의 휴대폰에서 정확도와 빠르기를 재 보지 못했다. 처음 쓸 때 답이 맞는지 보는 것은 어느 칩이나 같다
 * @property isUsable 거짓이면 설치를 권하지 않고 엔진에 내주지도 않는다. 전에 설치한 것은 지울 수 있다
 * @property recipe null 이면 [file] 을 그대로 받는다. 있으면 공식 파일을 받으면서 [file] 로 옮겨 적는다
 */
@Serializable
data class ModelSpec(
    val id: ModelId,
    val repository: String,
    val revision: String,
    val license: String,
    val precision: String,
    val file: PinnedFile,
    val recipe: Recipe? = null,
    val parts: List<FilePart> = emptyList(),
    val soc: String? = null,
    val isMeasured: Boolean = true,
    @Transient val isUsable: Boolean = !id.isRetired,
) {
    init {
        require(parts.isEmpty() || parts.sumOf(FilePart::size) == file.size) { "나눈 파일의 크기를 더한 것이 전체와 다르다: ${file.name}" }
    }

    /** 저장소에서 받는 파일의 이름과 크기. */
    val downloadName: String get() = recipe?.name ?: file.name
    val downloadSize: Long get() = recipe?.size ?: file.size

    /** 모델 저장소 주소 뒤에 붙는 경로. 가지 이름이 아니라 revision 이라 내용이 바뀌지 않는다. */
    val downloadPath: String get() = "$repository/resolve/$revision/$downloadName"
}

/** 앱에 들어 있는 고정된 목록. `scripts/models/make_catalog.py` 가 만든다. */
class ModelCatalog(val models: List<ModelSpec>) {
    fun find(id: ModelId): ModelSpec = models.first { it.id == id }

    /** 크기로 어느 모델의 파일인지 알아낸다. 내용이 맞는지는 설치하면서 블록마다 확인한다. */
    fun matching(size: Long): ModelSpec? = models.firstOrNull { it.file.size == size || it.recipe?.size == size }

    companion object {
        /**
         * @param soc 이 기기의 칩(`Build.SOC_MODEL`). 다른 칩에서만 도는 모델은 목록에 없다.
         * @param canTranscribe 거짓이면 이 기기에서 도는 모델이 하나도 없다. 전에 설치한 것을 지울 수 있게 목록에는 남긴다.
         */
        fun bundled(soc: String, canTranscribe: Boolean): ModelCatalog = ModelCatalog(
            Json.decodeFromString<List<ModelSpec>>(readBundled("catalog.json")).filter { it.soc == null || it.soc == soc }
                .map { if (canTranscribe) it else it.copy(isUsable = false) },
        )

        internal fun readBundled(name: String): String =
            checkNotNull(ModelCatalog::class.java.getResourceAsStream("/models/$name")) { "앱에 $name 이 없다" }
                .use { it.readBytes().decodeToString() }
    }
}
