package app.malgyeol.core.inference

import java.io.File
import kotlinx.coroutines.flow.Flow

enum class ModelRole {
    TRANSCRIPTION,

    /** 전사의 앞부분을 NPU 에서 돌리는 덧붙임. 없어도 [TRANSCRIPTION] 만으로 전사한다. */
    NPU_ENCODER,
    DIARIZATION,
}

/**
 * SHA-256 을 확인한 모델 파일. 엔진은 파일이 깨졌는지 알아채지 못하므로 확인하지 않은 파일로 만들면 안 된다.
 *
 * @property file 여러 파일로 된 모델이면 그것들이 든 폴더.
 * @property precision 모델의 정밀도(`q8_0`, `f16` 등).
 */
data class VerifiedModel(
    val file: File,
    val id: String,
    val revision: String,
    val precision: String,
    val sha256: String,
)

/** 설치가 끝나고 확인까지 된 모델만 내준다. 역할마다 기본으로 정한 것 하나다. */
interface VerifiedModels {
    /** 화면이 본다. 쓸 수 있는 것이 없으면 null 이고, 설치하거나 지우면 다시 흘러나온다. */
    fun observe(role: ModelRole): Flow<VerifiedModel?>

    /** 열기 직전에 부른다. 확인한 뒤로 파일이 바뀌었으면 null 이다. */
    suspend fun find(role: ModelRole): VerifiedModel?

    /** 엔진이 열지 못했다. 파일을 다시 확인할 까닭이 된다. */
    fun reportUnusable(role: ModelRole, model: VerifiedModel)
}
