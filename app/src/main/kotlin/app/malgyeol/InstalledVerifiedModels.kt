package app.malgyeol

import app.malgyeol.core.inference.ModelRole
import app.malgyeol.core.inference.VerifiedModel
import app.malgyeol.core.inference.VerifiedModels
import app.malgyeol.core.modelmanager.InstalledModel
import app.malgyeol.core.modelmanager.InstalledModels
import app.malgyeol.core.modelmanager.catalog.ModelId
import app.malgyeol.core.modelmanager.catalog.ModelTask
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/** 모델 관리가 확인한 모델을 처리기에 잇는다. 두 모듈은 서로 모른다. */
internal class InstalledVerifiedModels @Inject constructor(private val installed: InstalledModels) : VerifiedModels {
    override fun observe(role: ModelRole): Flow<VerifiedModel?> = default(role).map { it?.toVerified() }

    /** 맨 앞 모델 하나만 본다. 그 파일이 설치한 뒤로 바뀌었으면 다른 모델로 대신하지 않고 없다고 답한다. */
    override suspend fun find(role: ModelRole): VerifiedModel? =
        default(role).first()?.let { installed.find(it.id) }?.toVerified()

    override fun reportUnusable(role: ModelRole, model: VerifiedModel) =
        installed.verify(ModelId.entries.first { it.key == model.id })

    private fun default(role: ModelRole): Flow<InstalledModel?> = installed.available(role.task).map { it.firstOrNull() }
}

private val ModelRole.task: ModelTask
    get() = when (this) {
        ModelRole.TRANSCRIPTION -> ModelTask.TRANSCRIPTION
        ModelRole.NPU_ENCODER -> ModelTask.NPU_ENCODER
        ModelRole.DIARIZATION -> ModelTask.DIARIZATION
    }

private fun InstalledModel.toVerified() = VerifiedModel(file, id.key, revision, precision, sha256)
