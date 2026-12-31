package app.malgyeol

import app.malgyeol.core.inference.ModelRole
import app.malgyeol.core.inference.NpuChecks
import app.malgyeol.core.inference.VerifiedModel
import app.malgyeol.core.inference.VerifiedModels
import app.malgyeol.core.modelmanager.InstalledModel
import app.malgyeol.core.modelmanager.InstalledModels
import app.malgyeol.core.modelmanager.catalog.ModelId
import app.malgyeol.core.modelmanager.catalog.ModelTask
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/** 모델 관리가 확인한 모델을 처리기에 잇는다. 두 모듈은 서로 모른다. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class InstalledVerifiedModels @Inject constructor(
    private val installed: InstalledModels,
    private val npuChecks: NpuChecks,
) : VerifiedModels {
    override fun observe(role: ModelRole): Flow<VerifiedModel?> =
        default(role).flatMapLatest { model -> model?.toVerified()?.let { usable(role, it) } ?: flowOf(null) }

    /** 맨 앞 모델 하나만 본다. 그 파일이 설치한 뒤로 바뀌었으면 다른 모델로 대신하지 않고 없다고 답한다. */
    override suspend fun find(role: ModelRole): VerifiedModel? =
        default(role).first()?.let { installed.find(it.id) }?.toVerified()?.let { usable(role, it).first() }

    override fun reportUnusable(role: ModelRole, model: VerifiedModel) =
        installed.verify(ModelId.entries.first { it.key == model.id })

    /** 이 휴대폰의 NPU 가 맞는 답을 내지 못한 모델은 없는 것과 같다. 그러면 CPU 로 한다. */
    private fun usable(role: ModelRole, model: VerifiedModel): Flow<VerifiedModel?> =
        if (role != ModelRole.NPU_ENCODER) flowOf(model)
        else npuChecks.observe(model).map { check -> model.takeUnless { check?.isRight == false } }.distinctUntilChanged()

    private fun default(role: ModelRole): Flow<InstalledModel?> = installed.available(role.task).map { it.firstOrNull() }
}

private val ModelRole.task: ModelTask
    get() = when (this) {
        ModelRole.TRANSCRIPTION -> ModelTask.TRANSCRIPTION
        ModelRole.NPU_ENCODER -> ModelTask.NPU_ENCODER
        ModelRole.DIARIZATION -> ModelTask.DIARIZATION
    }

private fun InstalledModel.toVerified() = VerifiedModel(file, id.key, revision, precision, sha256)
