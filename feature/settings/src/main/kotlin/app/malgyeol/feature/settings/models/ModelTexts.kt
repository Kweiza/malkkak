package app.malgyeol.feature.settings.models

import android.content.res.Resources
import androidx.annotation.StringRes
import app.malgyeol.core.modelmanager.InstallActivity
import app.malgyeol.core.modelmanager.InstallActivity.Waiting.Why
import app.malgyeol.core.modelmanager.InstallProblem
import app.malgyeol.core.modelmanager.InstallProblem.Kind
import app.malgyeol.core.modelmanager.InstallRequest
import app.malgyeol.core.modelmanager.ModelStatus
import app.malgyeol.core.modelmanager.catalog.ModelId
import app.malgyeol.core.modelmanager.catalog.ModelTask
import app.malgyeol.core.ui.durationText
import app.malgyeol.core.ui.sizeText
import app.malgyeol.feature.settings.R

// 화면과 알림이 같은 말을 쓴다.

@get:StringRes
internal val ModelId.title: Int
    get() = when (this) {
        ModelId.ASR_F16 -> R.string.models_name_asr_f16
        ModelId.ASR_Q8 -> R.string.models_name_asr_q8
        ModelId.NPU_ENCODER -> R.string.models_name_npu_encoder
        ModelId.DIARIZATION -> R.string.models_name_diarization
    }

/** 하는 일. 모델의 이름을 모르는 사람에게 무엇을 받는지 알린다. */
@get:StringRes
internal val ModelTask.title: Int
    get() = when (this) {
        ModelTask.TRANSCRIPTION -> R.string.models_section_transcription
        ModelTask.NPU_ENCODER -> R.string.models_section_npu_encoder
        ModelTask.DIARIZATION -> R.string.models_section_diarization
    }

internal fun InstallActivity.progressIn(steps: Int): Int = (doneBytes * steps / totalBytes).toInt()

/** @param reach 화면이 아는 지금 연결. 모르면 null 이고, 그때는 무엇을 기다리는지 말하지 않는다 */
internal fun Resources.activityText(activity: InstallActivity, request: InstallRequest?, reach: Reach?): String {
    val amount = getString(R.string.models_amount, sizeText(activity.doneBytes), sizeText(activity.totalBytes))
    return when (activity) {
        is InstallActivity.Waiting ->
            listOfNotNull(amount.takeIf { activity.doneBytes > 0 }, getString(waitingText(activity, request, reach))).joinToString("\n")
        is InstallActivity.Receiving -> listOfNotNull(amount, remainingText(activity)).joinToString(" · ")
        is InstallActivity.Verifying ->
            if (activity.isYielding) getString(R.string.models_verifying_later) else getString(R.string.models_verifying, activity.progressIn(100))
        is InstallActivity.Stopped -> getString(R.string.models_stopped, amount)
    }
}

@StringRes
private fun waitingText(activity: InstallActivity.Waiting, request: InstallRequest?, reach: Reach?): Int {
    val isWifiOnly = (request as? InstallRequest.Download)?.wifiOnly
    return when {
        activity.why == Why.TURN -> R.string.models_waiting_next
        activity.why == Why.YIELDING -> R.string.models_waiting_recording
        isWifiOnly == true && reach == Reach.METERED_WIFI -> R.string.models_waiting_free_wifi
        isWifiOnly == true && reach != null && reach != Reach.WIFI -> R.string.models_waiting_wifi
        isWifiOnly == false && reach == Reach.NONE -> R.string.models_waiting_internet
        activity.why == Why.RETRY -> R.string.models_waiting_retry
        else -> R.string.models_waiting
    }
}

/** 연결을 기다리느라 받지 못하고 있다. */
internal fun ModelStatus.isHeldUp(reach: Reach?): Boolean =
    (activity as? InstallActivity.Waiting)?.let { waitingText(it, request, reach) in WAITING_FOR_CONNECTION } == true

private val WAITING_FOR_CONNECTION = setOf(
    R.string.models_waiting_free_wifi, R.string.models_waiting_wifi, R.string.models_waiting_internet, R.string.models_waiting_retry,
)

/** 빠르기를 아직 모르면 null. */
private fun Resources.remainingText(activity: InstallActivity.Receiving): String? {
    if (activity.bytesPerSecond <= 0) return null
    val seconds = (activity.totalBytes - activity.doneBytes) / activity.bytesPerSecond
    // 1분이 넘으면 초는 어림일 뿐이라 보이지 않는다.
    val rounded = if (seconds >= 60) (seconds + 59) / 60 * 60 else seconds + 1
    return getString(R.string.models_remaining, durationText(rounded * 1000))
}

internal fun Resources.problemText(problem: InstallProblem): String = when (problem.kind) {
    Kind.NO_SPACE -> getString(R.string.models_problem_space, sizeText(problem.amount))
    Kind.SERVER_REFUSED -> getString(R.string.models_problem_refused, problem.amount)
    Kind.SERVER_MISMATCH -> getString(R.string.models_problem_mismatch)
    Kind.WRONG_FILE -> getString(R.string.models_problem_wrong_file)
    Kind.FILE_DAMAGED -> getString(R.string.models_problem_file_damaged)
    Kind.FILE_UNREADABLE -> getString(R.string.models_problem_file_unreadable)
    Kind.DAMAGED -> getString(R.string.models_problem_damaged)
    Kind.STORAGE_FAILED -> getString(R.string.models_problem_storage)
}
