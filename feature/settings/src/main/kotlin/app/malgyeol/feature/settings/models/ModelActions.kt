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

/** 지금 할 수 있는 것을 권하는 차례로. 인터넷 권한이 없는 판에서는 내려받는 대신 파일로 설치한다. */
internal fun ModelStatus.actions(canDownload: Boolean): List<ModelAction> {
    fun receive(download: ModelAction, vararg others: ModelAction) = listOfNotNull(
        (if (canDownload) download else ModelAction.PICK_FILE).takeIf { spec.isUsable }, *others,
    )
    // 쓰지 않을 파일은 온전한지 읽어 볼 까닭이 없다.
    fun check(other: ModelAction) = listOfNotNull(ModelAction.CHECK.takeIf { spec.isUsable }, other)
    return when (val now = activity) {
        is InstallActivity.Waiting, is InstallActivity.Receiving ->
            listOfNotNull(ModelAction.CHANGE_NETWORK.takeIf { request is InstallRequest.Download }, ModelAction.PAUSE)
        is InstallActivity.Verifying -> when {
            // 몇 초면 끝난다.
            !now.isYielding -> emptyList()
            // 긴 녹음이 끝날 때까지 기다릴 수도 있다. 그동안 지울 길을 남긴다.
            installed == null || hasUpdate -> listOf(ModelAction.DISCARD)
            else -> listOf(ModelAction.DELETE)
        }
        is InstallActivity.Stopped -> if (now.doneBytes == now.totalBytes) {
            // 다 모았으니 어느 연결로 받을지 물을 것이 없다.
            check(ModelAction.DISCARD)
        } else receive(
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
            else -> check(ModelAction.DELETE)
        }
    }
}

/** 홈에 함께 놓이는 덜 끝난 모델들의 형편. */
internal enum class HomeState(@param:StringRes val title: Int) {
    RECEIVING(R.string.models_home_receiving),
    HELD_UP(R.string.models_home_held_up),
    STOPPED(R.string.models_home_stopped),
    CHECKING(R.string.models_home_checking),
}

/** 다 받아 확인하는 것은 바꾸거나 멈출 것이 없다. 하나라도 덜 받은 것이 있으면 그것을 두고 정한다. */
internal fun List<ModelStatus>.homeState(reach: Reach?): HomeState {
    val receiving = receiving()
    return when {
        receiving.isNotEmpty() -> if (receiving.all { it.isHeldUp(reach) }) HomeState.HELD_UP else HomeState.RECEIVING
        unchecked().isEmpty() -> HomeState.CHECKING
        else -> HomeState.STOPPED
    }
}

/** 받고 있거나 받을 때를 기다리는 것. */
internal fun List<ModelStatus>.receiving(): List<ModelStatus> = unchecked().filter(ModelStatus::isInProgress)

/** 다 받아 확인하는 것을 뺀 나머지. 연결을 고르거나 기다리는 것은 이것들의 일이다. */
internal fun List<ModelStatus>.unchecked(): List<ModelStatus> = filter { it.activity !is InstallActivity.Verifying }
