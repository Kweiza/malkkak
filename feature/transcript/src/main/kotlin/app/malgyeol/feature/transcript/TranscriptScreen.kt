package app.malgyeol.feature.transcript

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.malgyeol.core.common.clockText
import app.malgyeol.core.database.RecordingEditor
import app.malgyeol.core.database.model.Folder
import app.malgyeol.core.database.model.Gap
import app.malgyeol.core.database.model.GapKind
import app.malgyeol.core.database.model.Marker
import app.malgyeol.core.database.model.ProcessingStatus
import app.malgyeol.core.database.model.Recording
import app.malgyeol.core.database.model.RecordingState
import app.malgyeol.core.ui.BackButton
import app.malgyeol.core.ui.FolderChoice
import app.malgyeol.core.ui.Panel
import app.malgyeol.core.ui.RecordingMenu
import app.malgyeol.core.ui.ScreenPadding
import app.malgyeol.core.ui.SectionTitle
import app.malgyeol.core.ui.TitleAndDescription
import app.malgyeol.core.ui.currentLocale
import app.malgyeol.core.ui.dateText
import app.malgyeol.core.ui.durationText
import app.malgyeol.core.ui.tabular
import app.malgyeol.core.ui.timeText
import app.malgyeol.core.ui.toLocalDateTime
import app.malgyeol.core.ui.R as UiR

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TranscriptRoute(recordingId: String, onClose: () -> Unit, onExport: () -> Unit, onOpenModels: () -> Unit) {
    val viewModel = hiltViewModel<TranscriptViewModel, TranscriptViewModel.Factory>(key = recordingId) {
        it.create(recordingId)
    }
    val detail by viewModel.detail.collectAsStateWithLifecycle()
    val folders by viewModel.folders.collectAsStateWithLifecycle()
    val playback by viewModel.player.state.collectAsStateWithLifecycle()
    val waveform by viewModel.waveform.collectAsStateWithLifecycle()
    val isRecorderBusy by viewModel.isRecorderBusy.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()
    val hasModel by viewModel.hasModel.collectAsStateWithLifecycle()
    val transcript by viewModel.transcript.collectAsStateWithLifecycle()
    var isRestarting by rememberSaveable { mutableStateOf(false) }

    if (detail == DetailState.Deleted) LaunchedEffect(Unit) { onClose() }
    val shown = (detail as? DetailState.Shown)?.detail
    Scaffold(
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = { BackButton(onClose) },
                actions = { if (shown != null) DetailActions(shown.recording, folders, viewModel.editor, onExport) },
            )
        },
        bottomBar = {
            if (shown != null) {
                PlayerBar(
                    state = playback,
                    waveform = waveform,
                    detail = shown,
                    isBlocked = isRecorderBusy,
                    onPlayOrPause = { viewModel.player.playOrPause(shown.recording.title) },
                    onSeek = { viewModel.player.seekTo(it, shown.recording.title) },
                    onSpeed = viewModel.player::setSpeed,
                )
            }
        },
    ) { insets ->
        if (shown == null) return@Scaffold
        val seek = { position: Long -> viewModel.player.seekTo(position, shown.recording.title) }
        val lines = transcript?.lines.orEmpty()
        LazyColumn(
            Modifier.fillMaxSize().padding(insets),
            contentPadding = PaddingValues(start = ScreenPadding, end = ScreenPadding, bottom = 24.dp),
        ) {
            item { Heading(shown.recording) }
            val known = status
            if (known != null && transcript != null && shown.recording.state == RecordingState.SAVED) {
                item { SectionTitle(stringResource(R.string.transcript_section_text)) }
                item {
                    ProcessingPanel(
                        status = known,
                        hasModel = hasModel ?: return@item,
                        onStart = viewModel::transcribe,
                        onStop = viewModel::stopProcessing,
                        onResume = viewModel::resumeProcessing,
                        onOpenModels = onOpenModels,
                    )
                }
                if (known == ProcessingStatus.Done && lines.isEmpty()) {
                    item { Panel { TitleAndDescription(stringResource(R.string.transcript_no_speech), null, Modifier.padding(20.dp)) } }
                }
                if (lines.isNotEmpty()) {
                    item { Legend(lines) }
                    if (known != ProcessingStatus.Done) item { Spacer(Modifier.height(12.dp)) }
                    transcriptLines(lines, if (playback.isPlaying) lines.at(playback.positionMillis)?.id else null, seek)
                }
                if (known == ProcessingStatus.Done || known.waitsForUser) {
                    item {
                        TextButton({ isRestarting = true }, Modifier.fillMaxWidth().padding(top = 4.dp)) {
                            Text(stringResource(R.string.transcript_restart))
                        }
                    }
                }
            }
            if (shown.markers.isNotEmpty()) {
                item { SectionTitle(stringResource(R.string.transcript_section_markers)) }
                item {
                    Panel {
                        shown.markers.forEach { marker ->
                            MarkerRow(
                                marker,
                                onClick = { seek(marker.positionMillis) },
                                onDelete = { viewModel.editor.deleteMarker(marker.id) },
                            )
                        }
                    }
                }
            }
            if (shown.gaps.isNotEmpty()) {
                item { SectionTitle(stringResource(R.string.transcript_section_gaps)) }
                item { Panel(Modifier.padding(bottom = 4.dp)) { shown.gaps.forEach { GapRow(it) } } }
            }
        }
    }
    if (isRestarting) RestartDialog(onRestart = viewModel::transcribe, onDismiss = { isRestarting = false })
}

@Composable
private fun DetailActions(recording: Recording, folders: List<Folder>, editor: RecordingEditor, onExport: () -> Unit) {
    val choices = remember(folders) { folders.map { FolderChoice(it.id, it.name) } }
    IconButton({ editor.setFavorite(recording.id, !recording.isFavorite) }) {
        Icon(
            painterResource(if (recording.isFavorite) UiR.drawable.ic_star_fill else UiR.drawable.ic_star),
            stringResource(if (recording.isFavorite) UiR.string.ui_favorite_remove else UiR.string.ui_favorite_add),
        )
    }
    RecordingMenu(
        title = recording.title,
        isFavorite = recording.isFavorite,
        folderId = recording.folderId,
        folders = choices,
        onRename = { editor.rename(recording.id, it) },
        onFavorite = { editor.setFavorite(recording.id, it) },
        onMove = { editor.moveToFolder(recording.id, it) },
        onExport = onExport,
        onDelete = { editor.delete(recording.id) },
    )
}

@Composable
private fun Heading(recording: Recording) {
    val locale = currentLocale()
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val startedAt = recording.createdAt.toLocalDateTime()
    val facts = listOfNotNull(
        durationText(recording.durationMillis),
        recording.inputName,
        stringResource(R.string.transcript_format, recording.sampleRateHz / 1000),
    )
    Column(Modifier.padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(recording.title, style = MaterialTheme.typography.headlineSmall)
        Text(
            "${startedAt.dateText(locale)} ${startedAt.timeText(locale)}",
            color = muted, style = MaterialTheme.typography.bodyMedium,
        )
        Text(facts.joinToString(" · "), color = muted, style = MaterialTheme.typography.bodyMedium)
        val notice = when {
            recording.state == RecordingState.RECORDING -> R.string.transcript_unfinished
            recording.isRecovered -> R.string.transcript_recovered
            else -> null
        }
        if (notice != null) Text(stringResource(notice), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun MarkerRow(marker: Marker, onClick: () -> Unit, onDelete: () -> Unit) {
    val time = clockText(marker.positionMillis)
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 56.dp).padding(start = 20.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(time, style = MaterialTheme.typography.bodyLarge.tabular, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            marker.text ?: stringResource(R.string.transcript_marker_bookmark),
            Modifier.weight(1f).padding(vertical = 12.dp),
            style = MaterialTheme.typography.bodyLarge,
        )
        IconButton(onDelete) {
            Icon(
                painterResource(UiR.drawable.ic_close),
                stringResource(R.string.transcript_marker_delete, time),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun GapRow(gap: Gap) {
    val length = if (gap.lostMillis < 1000) stringResource(R.string.transcript_gap_short) else durationText(gap.lostMillis)
    val reason = when (gap.kind) {
        GapKind.USER_PAUSE -> R.string.transcript_gap_pause
        GapKind.SILENCED_BY_SYSTEM -> R.string.transcript_gap_silenced
        GapKind.DEVICE_LOST -> R.string.transcript_gap_device_lost
        GapKind.OVERRUN -> R.string.transcript_gap_overrun
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            clockText(gap.positionMillis),
            style = MaterialTheme.typography.bodyLarge.tabular,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(stringResource(reason, length), style = MaterialTheme.typography.bodyLarge)
    }
}
