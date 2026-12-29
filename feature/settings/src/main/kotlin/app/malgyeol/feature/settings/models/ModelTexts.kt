package app.malgyeol.feature.settings.models

import android.content.res.Resources
import android.icu.text.NumberFormat
import androidx.annotation.StringRes
import app.malgyeol.core.modelmanager.InstallActivity
import app.malgyeol.core.modelmanager.InstallProblem
import app.malgyeol.core.modelmanager.InstallProblem.Kind
import app.malgyeol.core.modelmanager.catalog.ModelId
import app.malgyeol.core.ui.durationText
import app.malgyeol.core.ui.textLocale
import app.malgyeol.feature.settings.R

// 화면과 알림이 같은 말을 쓴다.

@get:StringRes
internal val ModelId.title: Int
    get() = when (this) {
        ModelId.ASR_F16 -> R.string.models_name_asr_f16
        ModelId.ASR_Q8 -> R.string.models_name_asr_q8
        ModelId.DIARIZATION -> R.string.models_name_diarization
    }

/** 「4.34 GB」. 저장소 화면과 같은 십진 단위를 쓴다. */
internal fun Resources.sizeText(bytes: Long): String {
    val (unit, divisor, digits) = when {
        bytes >= 1_000_000_000 -> Triple("GB", 1e9, 2)
        bytes >= 1_000_000 -> Triple("MB", 1e6, 0)
        else -> Triple("KB", 1e3, 0)
    }
    val number = NumberFormat.getInstance(textLocale).apply { maximumFractionDigits = digits; minimumFractionDigits = digits }
    return "${number.format(bytes / divisor)} $unit"
}

internal fun InstallActivity.progressIn(steps: Int): Int = (doneBytes * steps / totalBytes).toInt()

internal fun Resources.activityText(activity: InstallActivity): String {
    val amount = getString(R.string.models_amount, sizeText(activity.doneBytes), sizeText(activity.totalBytes))
    return when (activity) {
        is InstallActivity.Waiting -> getString(R.string.models_waiting)
        is InstallActivity.Receiving -> listOfNotNull(amount, remainingText(activity)).joinToString(" · ")
        is InstallActivity.Verifying -> getString(R.string.models_verifying, activity.progressIn(100))
        is InstallActivity.Stopped -> getString(R.string.models_stopped, amount)
    }
}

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
