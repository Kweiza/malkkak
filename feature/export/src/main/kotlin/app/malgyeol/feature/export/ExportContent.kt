package app.malgyeol.feature.export

import android.content.res.Resources
import android.webkit.MimeTypeMap
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.export.ExportFormat
import app.malgyeol.core.export.ExportLabels
import app.malgyeol.core.importer.isSoundOnly
import app.malgyeol.core.ui.dateText
import app.malgyeol.core.ui.durationText
import app.malgyeol.core.ui.textLocale
import app.malgyeol.core.ui.timeText
import java.io.File

/** 무엇을 내보낼지. */
sealed interface ExportChoice {
    data object Audio : ExportChoice
    data class Text(val format: ExportFormat) : ExportChoice
}

/** 내보낼 소리 파일. [isImported] 면 밖에서 가져온 파일 그대로이고, 아니면 이 앱의 WAV 다. 영상은 들어 있지 않다. */
internal data class AudioToExport(val file: File, val bytes: Long, val isImported: Boolean) {
    val extension: String get() = file.extension
    val mimeType: String get() = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "application/octet-stream"
}

/** 파일이 없으면 null. */
internal fun RecordingFiles.audioToExport(recordingId: String): AudioToExport? {
    val original = storedOriginal(recordingId)?.takeIf(File::isSoundOnly)
    val file = original ?: audio(recordingId).takeIf(File::isFile) ?: return null
    return AudioToExport(file, file.length(), isImported = original != null)
}

internal fun Resources.exportLabels() = ExportLabels(
    speaker = { getString(R.string.export_label_speaker, it) },
    unknownSpeaker = getString(R.string.export_label_speaker_unknown),
    uncertain = getString(R.string.export_label_uncertain),
    partlyUncertain = getString(R.string.export_label_partly_uncertain),
    overlapped = getString(R.string.export_label_overlapped),
    failed = getString(R.string.export_label_failed),
    bookmark = getString(R.string.export_label_bookmark),
    memo = getString(R.string.export_label_memo),
    details = { startedAt, millis ->
        val moment = startedAt.toZonedDateTime()
        // 소리 없이 북마크와 메모만 남은 녹음에는 적을 길이가 없다.
        listOfNotNull("${moment.dateText(textLocale)} ${moment.timeText(textLocale)}", durationText(millis).takeIf { millis > 0 }).joinToString(" · ")
    },
)
