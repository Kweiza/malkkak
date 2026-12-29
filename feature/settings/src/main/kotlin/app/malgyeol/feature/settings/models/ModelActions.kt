package app.malgyeol.feature.settings.models

import androidx.annotation.StringRes
import app.malgyeol.core.modelmanager.InstallActivity
import app.malgyeol.core.modelmanager.InstallProblem
import app.malgyeol.core.modelmanager.InstallRequest
import app.malgyeol.core.modelmanager.ModelStatus
import app.malgyeol.feature.settings.R

internal enum class ModelAction(@param:StringRes val label: Int) {
    DOWNLOAD(R.string.models_download),
    RESUME(R.string.models_resume),
    RETRY(R.string.models_retry),
    REPAIR(R.string.models_repair),
    UPDATE(R.string.models_update),
    CHANGE_NETWORK(R.string.models_change_network),
    PAUSE(R.string.models_pause),
    PICK_FILE(R.string.models_pick_file),
    CHECK(R.string.models_check),
    DISCARD(R.string.models_discard),
    DELETE(R.string.models_delete),
}

/**
 * 지금 할 수 있는 것을 권하는 차례로. 인터넷 권한이 없는 판([canUseNetwork] 가 false)과 받을 자리가 없는 모델은
 * 내려받는 대신 파일로 설치한다.
 */
internal fun ModelStatus.actions(canUseNetwork: Boolean): List<ModelAction> {
    val canDownload = canUseNetwork && spec.canDownload
    fun receive(download: ModelAction, vararg others: ModelAction) = listOfNotNull(
        (if (canDownload) download else ModelAction.PICK_FILE).takeIf { spec.id.isUsable }, *others,
    )
    return when (val now = activity) {
        is InstallActivity.Waiting, is InstallActivity.Receiving ->
            listOfNotNull(ModelAction.CHANGE_NETWORK.takeIf { request is InstallRequest.Download }, ModelAction.PAUSE)
        is InstallActivity.Verifying -> emptyList()
        is InstallActivity.Stopped -> receive(
            when (now.problem?.kind) {
                null -> ModelAction.RESUME
                InstallProblem.Kind.DAMAGED -> ModelAction.REPAIR
                else -> ModelAction.RETRY
            },
            ModelAction.DISCARD,
        )
        null -> when {
            installed == null -> receive(ModelAction.DOWNLOAD)
            hasUpdate -> receive(ModelAction.UPDATE, ModelAction.DELETE)
            else -> listOf(ModelAction.CHECK, ModelAction.DELETE)
        }
    }
}
