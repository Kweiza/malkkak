package app.malgyeol.feature.home

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.malgyeol.core.database.RecordingEditor
import app.malgyeol.core.database.model.ProcessingStatus
import app.malgyeol.core.database.model.Recording
import app.malgyeol.core.database.model.RecordingState
import app.malgyeol.core.database.model.RunStage
import app.malgyeol.core.ui.FolderChoice
import app.malgyeol.core.ui.PanelDivider
import app.malgyeol.core.ui.PanelPadding
import app.malgyeol.core.ui.ProgressLine
import app.malgyeol.core.ui.RecordingMenu
import app.malgyeol.core.ui.durationText
import app.malgyeol.core.ui.panel
import app.malgyeol.core.ui.tabular
import app.malgyeol.core.ui.R as UiR

/** 상태를 얼마나 도드라지게 말할지. 다 된 것은 조용히, 손이 가야 하는 것은 눈에 띄게 한다. */
internal enum class StatusTone { QUIET, DONE, BUSY, RECORDING, FAILED }

/** @property percent 진행률을 함께 말하는 상태에만 있다. */
internal data class RowStatus(@param:StringRes val label: Int, val tone: StatusTone = StatusTone.QUIET, val percent: Int? = null)

internal fun rowStatus(
    recording: Recording,
    isActive: Boolean,
    processing: ProcessingStatus?,
    hasModel: Boolean,
): RowStatus = when {
    isActive -> RowStatus(R.string.home_status_recording, StatusTone.RECORDING)
    recording.state == RecordingState.RECORDING -> RowStatus(R.string.home_status_unfinished, StatusTone.FAILED)
    else -> when (processing) {
        null, ProcessingStatus.None ->
            RowStatus(if (hasModel) R.string.home_status_waiting else R.string.home_status_model_missing)
        is ProcessingStatus.Queued -> RowStatus(R.string.home_status_queued)
        is ProcessingStatus.Running -> when (processing.stage) {
            RunStage.TRANSCRIBE -> RowStatus(R.string.home_status_transcribing, StatusTone.BUSY, processing.percent)
            RunStage.DIARIZE -> RowStatus(R.string.home_status_diarizing, StatusTone.BUSY, processing.percent)
        }
        is ProcessingStatus.Paused -> RowStatus(R.string.home_status_paused)
        is ProcessingStatus.Cancelled -> RowStatus(R.string.home_status_cancelled)
        is ProcessingStatus.Failed -> when (processing.stage) {
            RunStage.TRANSCRIBE -> RowStatus(R.string.home_status_transcribe_failed, StatusTone.FAILED)
            RunStage.DIARIZE -> RowStatus(R.string.home_status_diarize_failed, StatusTone.FAILED)
        }
        ProcessingStatus.Done -> RowStatus(R.string.home_status_done, StatusTone.DONE)
    }
}

/** 올림하지 않는다. 다 되기 전에 100 이라고 하지 않으려는 것이다. */
private val ProcessingStatus.Unfinished.percent: Int get() = (progress * 100).toInt()

/** @param madeAt 언제 녹음했나. 어느 묶음에 들었느냐에 따라 시각이거나 날짜다. */
@Composable
internal fun RecordingRow(
    recording: Recording,
    madeAt: String,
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
    Surface(modifier.fillMaxWidth(), shape = shape, color = MaterialTheme.colorScheme.panel) {
        Column {
            Row(
                Modifier
                    .clickable(onClick = onOpen)
                    .heightIn(min = 76.dp)
                    .padding(start = PanelPadding, top = 12.dp, bottom = 12.dp, end = if (isActive) PanelPadding else 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        recording.title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Summary(recording, madeAt, status)
                    if (status.percent != null) ProgressLine(status.percent / 100f, Modifier.padding(top = 8.dp, bottom = 2.dp, end = 8.dp))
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
            if (hasDivider) PanelDivider()
        }
    }
}

// 글자가 커서 줄이 바뀔 때 「57분 31초」 가운데나 점 뒤가 아니라 점 앞에서 바뀌게 한다.
private const val NO_BREAK = '\u00A0'
private const val DOT = " ·$NO_BREAK"
private fun String.unbroken() = replace(' ', NO_BREAK)

/** 「오전 7:41 · 3분 12초 · 전사 실패」. 녹음 중이면 길이는 아직 없고, 전사가 다 된 것은 글 대신 작은 그림으로 알린다. */
@Composable
private fun Summary(recording: Recording, madeAt: String, status: RowStatus) {
    val colors = MaterialTheme.colorScheme
    val facts = listOfNotNull(
        madeAt.unbroken(),
        durationText(recording.durationMillis).unbroken().takeIf { recording.state == RecordingState.SAVED },
        stringResource(R.string.home_status_recovered).takeIf { recording.isRecovered },
    )
    val word = if (status.percent == null) stringResource(status.label) else stringResource(status.label, status.percent)
    val emphasis = when (status.tone) {
        StatusTone.QUIET, StatusTone.DONE -> SpanStyle()
        StatusTone.BUSY -> SpanStyle(colors.onSurface)
        StatusTone.RECORDING -> SpanStyle(colors.tertiary, fontWeight = FontWeight.SemiBold)
        StatusTone.FAILED -> SpanStyle(colors.error, fontWeight = FontWeight.SemiBold)
    }
    val text = buildAnnotatedString {
        append(facts.joinToString(DOT))
        if (status.tone != StatusTone.DONE) {
            append(DOT)
            withStyle(emphasis) { append(word) }
        }
    }
    Row(
        Modifier.padding(top = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text,
            Modifier.weight(1f, fill = false),
            style = MaterialTheme.typography.bodyMedium.tabular,
            color = colors.onSurfaceVariant,
        )
        if (status.tone == StatusTone.DONE) SmallIcon(UiR.drawable.ic_text, word)
        if (recording.isFavorite) SmallIcon(UiR.drawable.ic_star_fill, stringResource(R.string.home_filter_favorites))
    }
}

/** 글 사이에 놓이는 그림. 글자 크기를 따라 커진다. */
@Composable
private fun SmallIcon(@DrawableRes icon: Int, description: String) {
    val size = with(LocalDensity.current) { 16.sp.toDp() }
    Icon(painterResource(icon), description, Modifier.size(size), tint = MaterialTheme.colorScheme.onSurfaceVariant)
}
