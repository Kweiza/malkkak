package app.malgyeol.feature.home

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.malgyeol.core.database.RecordingEditor
import app.malgyeol.core.database.model.ProcessingStatus
import app.malgyeol.core.database.model.Recording
import app.malgyeol.core.database.model.RecordingState
import app.malgyeol.core.database.model.RunStage
import app.malgyeol.core.ui.FolderChoice
import app.malgyeol.core.ui.RecordingMenu
import app.malgyeol.core.ui.currentLocale
import app.malgyeol.core.ui.durationText
import app.malgyeol.core.ui.panel
import app.malgyeol.core.ui.timeText
import app.malgyeol.core.ui.toLocalDateTime
import app.malgyeol.core.ui.R as UiR

/** @property percent 진행률을 함께 말하는 상태에만 있다. */
internal data class RowStatus(@param:StringRes val label: Int, val percent: Int? = null)

internal fun rowStatus(
    recording: Recording,
    isActive: Boolean,
    processing: ProcessingStatus?,
    hasModel: Boolean,
): RowStatus = when {
    isActive -> RowStatus(R.string.home_status_recording)
    recording.state == RecordingState.RECORDING -> RowStatus(R.string.home_status_unfinished)
    else -> when (processing) {
        null, ProcessingStatus.None ->
            RowStatus(if (hasModel) R.string.home_status_waiting else R.string.home_status_model_missing)
        is ProcessingStatus.Queued -> RowStatus(R.string.home_status_queued)
        is ProcessingStatus.Running -> when (processing.stage) {
            RunStage.TRANSCRIBE -> RowStatus(R.string.home_status_transcribing, (processing.progress * 100).toInt())
            RunStage.DIARIZE -> RowStatus(R.string.home_status_diarizing, (processing.progress * 100).toInt())
        }
        is ProcessingStatus.Paused -> RowStatus(R.string.home_status_paused)
        is ProcessingStatus.Cancelled -> RowStatus(R.string.home_status_cancelled)
        is ProcessingStatus.Failed -> when (processing.stage) {
            RunStage.TRANSCRIBE -> RowStatus(R.string.home_status_transcribe_failed)
            RunStage.DIARIZE -> RowStatus(R.string.home_status_diarize_failed)
        }
        ProcessingStatus.Done -> RowStatus(R.string.home_status_done)
    }
}

@Composable
internal fun RecordingRow(
    recording: Recording,
    status: RowStatus,
    isActive: Boolean,
    folders: List<FolderChoice>,
    shape: Shape,
    hasDivider: Boolean,
    onOpen: () -> Unit,
    onExport: () -> Unit,
    editor: RecordingEditor,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Surface(modifier.fillMaxWidth(), shape = shape, color = colors.panel) {
        Column {
            Row(
                Modifier.clickable(onClick = onOpen).padding(start = 20.dp, top = 14.dp, bottom = 14.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            recording.title,
                            Modifier.weight(1f, fill = false),
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (recording.isFavorite) {
                            Icon(
                                painterResource(UiR.drawable.ic_star_fill),
                                stringResource(R.string.home_filter_favorites),
                                Modifier.size(16.dp),
                                tint = colors.onSurfaceVariant,
                            )
                        }
                    }
                    Text(recording.summary(status), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                }
                if (!isActive) {
                    RecordingMenu(
                        title = recording.title,
                        isFavorite = recording.isFavorite,
                        folderId = recording.folderId,
                        folders = folders,
                        onRename = { editor.rename(recording.id, it) },
                        onFavorite = { editor.setFavorite(recording.id, it) },
                        onMove = { editor.moveToFolder(recording.id, it) },
                        onExport = onExport,
                        onDelete = { editor.delete(recording.id) },
                    )
                }
            }
            if (hasDivider) HorizontalDivider(Modifier.padding(horizontal = 20.dp), color = colors.outlineVariant)
        }
    }
}

/** 「오전 7:41 · 3분 12초 · 되살린 녹음 · 전사 준비 중」. 녹음 중이면 길이는 아직 없다. */
@Composable
private fun Recording.summary(status: RowStatus): String = listOfNotNull(
    createdAt.toLocalDateTime().timeText(currentLocale()),
    durationText(durationMillis).takeIf { state == RecordingState.SAVED },
    stringResource(R.string.home_status_recovered).takeIf { isRecovered },
    if (status.percent == null) stringResource(status.label) else stringResource(status.label, status.percent),
).joinToString(" · ")
