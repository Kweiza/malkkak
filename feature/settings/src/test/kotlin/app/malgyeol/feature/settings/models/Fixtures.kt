package app.malgyeol.feature.settings.models

import app.malgyeol.core.common.Edits
import app.malgyeol.core.modelmanager.InstallActivity
import app.malgyeol.core.modelmanager.InstallRequest
import app.malgyeol.core.modelmanager.InstalledModel
import app.malgyeol.core.modelmanager.ModelStatus
import app.malgyeol.core.modelmanager.catalog.ModelCatalog
import app.malgyeol.core.modelmanager.catalog.ModelId
import java.io.File
import kotlinx.coroutines.runBlocking

private val catalog = ModelCatalog.bundled("SM8650", canTranscribe = true)

internal fun status(activity: InstallActivity?, id: ModelId = ModelId.ASR_Q8, request: InstallRequest? = null) =
    ModelStatus(catalog.find(id), installed = null, activity, request)

internal fun absent(id: ModelId = ModelId.ASR_Q8) = status(null, id)

internal fun installed(id: ModelId, sha256: String = catalog.find(id).file.sha256) =
    ModelStatus(catalog.find(id), verified(id, sha256), activity = null)

/** 전사를 못 하는 휴대폰에서 본 것. */
internal fun ModelStatus.onRecordOnlyPhone() = copy(spec = ModelCatalog.bundled("SM8650", canTranscribe = false).find(spec.id))

/** 확인을 거치지 않고는 만들 수 없게 닫아 둔 것이라 시험에서만 억지로 연다. */
private fun verified(id: ModelId, sha256: String): InstalledModel {
    val spec = catalog.find(id)
    return InstalledModel::class.java.declaredConstructors.single { it.parameterCount == 6 }
        .newInstance(id, spec.revision, spec.precision, sha256, spec.file.size, File("/없는/파일")) as InstalledModel
}

/** 받고 있는 중. */
internal fun receiving(id: ModelId, doneBytes: Long, wifiOnly: Boolean): ModelStatus =
    status(InstallActivity.Receiving(doneBytes, catalog.find(id).file.size, 0), id, InstallRequest.Download(id, wifiOnly))

/** 설정을 부른 자리에서 곧바로 바꾼다. */
internal object DirectEdits : Edits {
    override fun launch(edit: suspend () -> Unit) = runBlocking { edit() }
    override suspend fun <T : Any> run(edit: suspend () -> T): T = edit()
    override suspend fun <T : Any> quietly(edit: suspend () -> T): T = edit()
}
