package app.malgyeol.feature.transcript

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.malgyeol.core.database.model.Marker
import app.malgyeol.core.database.model.ProcessingStatus
import app.malgyeol.core.database.model.Recording
import app.malgyeol.core.database.model.RecordingDetail
import app.malgyeol.core.database.model.RecordingState
import app.malgyeol.core.database.model.TranscriptEdit
import app.malgyeol.core.database.model.TranscriptVersion
import app.malgyeol.core.database.model.person
import app.malgyeol.core.processing.StartChoice
import app.malgyeol.core.processing.speakerCountText
import app.malgyeol.core.ui.ActionChip
import app.malgyeol.core.ui.BackButton
import app.malgyeol.core.ui.ChoiceRow
import app.malgyeol.core.ui.DestructiveDialog
import app.malgyeol.core.ui.FolderChoice
import app.malgyeol.core.ui.Panel
import app.malgyeol.core.ui.PanelPadding
import app.malgyeol.core.ui.RecordingMenu
import app.malgyeol.core.ui.ScreenPadding
import app.malgyeol.core.ui.ScrolledUnder
import app.malgyeol.core.ui.SectionTitle
import app.malgyeol.core.ui.TitleAndDescription
import app.malgyeol.core.ui.R as UiR

/** 전사의 첫 칸이 목록에서 몇 번째 항목인가. 그 앞에는 제목과 도구가 든 항목 하나뿐이다. */
private const val FIRST_ROW = 1

/** 전사를 읽고 듣는 화면. 위에 여는 창은 [Overlays], 찾기는 [Finding], 전사 시키기는 [ProcessingSetup] 이 맡는다. */
@Composable
internal fun ReadingScreen(
    viewModel: TranscriptViewModel,
    shown: RecordingDetail?,
    page: TranscriptPage?,
    edits: List<TranscriptEdit>,
    list: LazyListState,
    snackbar: SnackbarHostState,
    onClose: () -> Unit,
    onExport: () -> Unit,
    onInstallModels: () -> Unit,
    onManageModels: () -> Unit,
    onOpen: (Opened, Long?) -> Unit,
) {
    val setup by viewModel.setup.collectAsStateWithLifecycle()
    val selection by viewModel.selection.collectAsStateWithLifecycle()
    val madeWith by viewModel.madeWith.collectAsStateWithLifecycle()
    val isRecorderBusy by viewModel.isRecorderBusy.collectAsStateWithLifecycle()
    val isSeparatingAsked by viewModel.isSeparatingAsked.collectAsStateWithLifecycle()
    val refusal by viewModel.refusal.collectAsStateWithLifecycle()
    var overlay by rememberSaveable { mutableStateOf<Overlay?>(null) }

    val rows = remember(page, selection?.speakerId) {
        val only = selection?.speakerId
        page?.rows.orEmpty().let { rows -> if (only == null) rows else rows.filter { it.line.speaker.person?.id == only } }
    }
    val position = viewModel.player.position.collectAsStateWithLifecycle()
    // 자주 바뀌는 위치를 여기서 읽지 않는다. 들리는 낱말이 바뀔 때만, 그 줄만 다시 그린다.
    val playing = remember(rows, selection == null) {
        derivedStateOf { if (selection == null && position.value > 0) rows.playingAt(position.value) else null }
    }
    val follower = rememberFollower(list, FIRST_ROW, playing)
    val finding = rememberFinding(viewModel, rows, follower)
    val marks = LineMarks(playing, remember(finding.marked) { finding.marked.groupBy { it.row } }, finding.chosenMatch)
    // 처리하는 중인지 아직 모르면 고치지 못하게 한다. 화자를 나누는 중이면 고친 것이 곧 지워진다.
    val canEdit = page?.isEditable == true && setup?.isWorking == false
    var titleHeight by remember { mutableIntStateOf(Int.MAX_VALUE) }

    val listening = Listening(
        playFrom = { if (!isRecorderBusy) { follower.resume(); viewModel.player.playFrom(it) } },
        repeat = { if (!isRecorderBusy) { follower.resume(); viewModel.player.playRepeating(it.range()) } },
    )
    val start = { choice: StartChoice ->
        if (setup?.isMissingSpeakerModel == true) overlay = Overlay.NoSpeakerModel(choice) else viewModel.transcribe(choice)
    }

    Scaffold(
        topBar = {
            ReadingBar(
                viewModel, shown?.recording, hasText = page?.rows?.isNotEmpty() == true, finding, selection, list, titleHeight,
                onClose, onExport, onPick = { overlay = Overlay.PickSpeaker(it) },
            )
        },
        bottomBar = { if (shown != null) ReadingPlayer(viewModel, shown, follower, isBlocked = isRecorderBusy) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { insets ->
        if (shown == null) return@Scaffold
        Box(Modifier.fillMaxSize().padding(insets)) {
            val actions = LineActions(
                onPlayFrom = listening.playFrom,
                onMore = { overlay = Overlay.Line(it.id) },
                onToggle = { line ->
                    val now = selection ?: LineSelection()
                    viewModel.selection.value =
                        now.copy(lineIds = if (line.id in now.lineIds) now.lineIds - line.id else now.lineIds + line.id)
                },
                onWord = { overlay = Overlay.Word(it.id) },
                onWords = { overlay = Overlay.Words(it.key) },
            )
            LazyColumn(
                Modifier.fillMaxSize().onPlaced { follower.viewport = it },
                state = list,
                contentPadding = PaddingValues(start = ScreenPadding, end = ScreenPadding, bottom = 24.dp),
            ) {
                // 여기 한 항목에 다 넣는다. 전사의 첫 칸이 늘 [FIRST_ROW] 번째여야 재생 자리를 따라갈 수 있다.
                item(key = "top") {
                    Column {
                        Heading(shown.recording, onTitleHeight = { titleHeight = it })
                        MarkedPlaces(
                            shown.markers, shown.gaps, isBrief = rows.isNotEmpty(),
                            onOpen = { marker: Marker -> listening.playFrom(marker.positionMillis) }.takeIf { shown.recording.hasSound },
                            onDelete = { if (it.text == null) viewModel.editor.deleteMarker(it.id) else overlay = Overlay.DeleteMemo(it.id) },
                        )
                        val known = setup?.takeIf { shown.recording.state == RecordingState.SAVED && shown.recording.hasSound }
                        if (known != null && page != null) {
                            ProcessingSection(viewModel, known, hasText = page.rows.isNotEmpty(), start, onInstallModels, onManageModels)
                            if (page.rows.isNotEmpty()) {
                                TranscriptTools(page, edits, canEdit, viewModel::show, onSpeakers = { overlay = Overlay.Speakers }, onOpen)
                                Legend(page)
                            }
                        }
                    }
                }
                itemsIndexed(rows, key = { _, row -> row.key }, contentType = { _, _ -> "line" }) { i, row ->
                    LineRow(
                        row, i, isFirst = i == 0, isLast = i == rows.lastIndex,
                        isNewSpeaker = i == 0 || rows[i - 1].line.speaker != row.line.speaker,
                        isSelected = selection?.let { row.line.id in it.lineIds },
                        canEdit = canEdit && row.line.isEditable,
                        marks, follower, actions,
                    )
                }
                if (page != null && selection == null) {
                    if (madeWith.isNotEmpty()) item(key = "madeWith") { BottomButton(R.string.transcript_made_with) { overlay = Overlay.MadeWith } }
                    if (setup?.canRestart == true) item(key = "restart") { BottomButton(R.string.transcript_restart) { overlay = Overlay.Restart } }
                }
            }
            val isAway by remember(playing, follower) { derivedStateOf { !follower.isOn && playing.value != null } }
            if (isAway && finding.query == null) {
                Button(follower::start, Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp)) {
                    Text(stringResource(R.string.transcript_follow))
                }
            }
        }
    }

    if (isSeparatingAsked) {
        DestructiveDialog(
            stringResource(R.string.transcript_separate_title), stringResource(R.string.transcript_separate_body),
            stringResource(R.string.transcript_separate_action), onConfirm = viewModel::separateSpeakersAnyway, onDismiss = { viewModel.isSeparatingAsked.value = false },
        )
    }
    refusal?.let { RefusalDialog(it, onDismiss = { viewModel.refusal.value = null }) }
    overlay?.let { now ->
        Overlays(
            now, viewModel, page, shown?.markers.orEmpty(), setup, listening, start, onInstallModels, onOpen,
            onOpen = { overlay = it }, onClose = { if (overlay == now) overlay = null },
        )
    }
}

/** 글을 다 읽은 아래에 두는 단추. */
@Composable
private fun BottomButton(@StringRes label: Int, onClick: () -> Unit) =
    TextButton(onClick, Modifier.fillMaxWidth().padding(top = 4.dp)) { Text(stringResource(label)) }

/** 고르는 중이면 고른 것, 찾는 중이면 찾는 칸, 아니면 제목과 녹음에 할 일. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReadingBar(
    viewModel: TranscriptViewModel,
    recording: Recording?,
    hasText: Boolean,
    finding: Finding,
    selection: LineSelection?,
    list: LazyListState,
    titleHeight: Int,
    onClose: () -> Unit,
    onExport: () -> Unit,
    onPick: (Set<Long>) -> Unit,
) {
    val isUnderBar by remember { derivedStateOf { list.canScrollBackward } }
    // 큰 제목이 막대 밑으로 다 들어간 뒤에 막대가 이름을 이어받는다.
    val isTitleGone by remember(titleHeight) {
        derivedStateOf { list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset >= titleHeight }
    }
    ScrolledUnder(isUnderBar) {
        when {
            selection != null -> SelectionBar(
                selection.lineIds.size, onChangeSpeaker = { onPick(selection.lineIds) }, onClose = { viewModel.selection.value = null },
            )
            finding.query != null -> SearchBar(
                finding.query, finding.matches.size, finding.chosen,
                onQuery = { viewModel.query.value = it }, onMove = finding::move, onClose = viewModel::closeSearch,
            )
            else -> TopAppBar(
                title = {
                    AnimatedVisibility(isTitleGone, enter = fadeIn(), exit = fadeOut()) {
                        Text(recording?.title.orEmpty(), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                },
                navigationIcon = { BackButton(onClose) },
                actions = {
                    if (hasText) {
                        IconButton(viewModel::openSearch) {
                            Icon(painterResource(UiR.drawable.ic_search), stringResource(R.string.transcript_search))
                        }
                    }
                    if (recording != null) DetailActions(viewModel, recording, onExport)
                },
            )
        }
    }
}

@Composable
private fun ReadingPlayer(viewModel: TranscriptViewModel, shown: RecordingDetail, follower: Follower, isBlocked: Boolean) {
    val playback by viewModel.player.state.collectAsStateWithLifecycle()
    val waveform by viewModel.waveform.collectAsStateWithLifecycle()
    PlayerBar(
        state = playback,
        positions = viewModel.player.position,
        waveform = waveform,
        detail = shown,
        isBlocked = isBlocked,
        onPlayOrPause = { viewModel.player.playOrPause() },
        onSeek = { follower.resume(); viewModel.player.seekTo(it) },
        onSpeed = viewModel.player::setSpeed,
        onRepeat = viewModel.player::nextRepeat,
    )
}

/** @param hasText 옮긴 글이 아래에 있다. */
@Composable
private fun ProcessingSection(
    viewModel: TranscriptViewModel,
    setup: ProcessingSetup,
    hasText: Boolean,
    onStart: (StartChoice) -> Unit,
    onInstallModels: () -> Unit,
    onManageModels: () -> Unit,
) {
    // 글이 있으면 그것이 전사인 줄 안다. 이름 없이 바로 시작한다.
    if (hasText) Spacer(Modifier.height(12.dp)) else SectionTitle(stringResource(R.string.transcript_section_text))
    ProcessingPanel(
        setup, onStart,
        onStop = viewModel::stopProcessing,
        onResume = viewModel::resumeProcessing,
        onSeparateSpeakers = viewModel::separateSpeakers,
        onInstallModels = onInstallModels,
        onManageModels = onManageModels,
    )
    if (setup.status is ProcessingStatus.Done && !hasText) {
        Panel { TitleAndDescription(stringResource(R.string.transcript_no_speech), null, Modifier.padding(PanelPadding)) }
    }
}

@Composable
private fun TranscriptTools(
    page: TranscriptPage,
    edits: List<TranscriptEdit>,
    canEdit: Boolean,
    onShow: (TranscriptVersion) -> Unit,
    onSpeakers: () -> Unit,
    onOpen: (Opened, Long?) -> Unit,
) {
    if (canEdit) {
        FlowRow(Modifier.padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (page.transcript.speakers.isNotEmpty()) {
                ActionChip(speakerCountText(page.transcript.speakers.size, LocalResources.current), onSpeakers)
            }
            ActionChip(stringResource(R.string.dictionary), { onOpen(Opened.DICTIONARY, null) })
            if (edits.isNotEmpty()) ActionChip(stringResource(R.string.transcript_history), { onOpen(Opened.HISTORY, null) })
        }
    }
    if (page.version == TranscriptVersion.ORIGINAL || edits.any { !it.isUndone }) {
        Box(Modifier.padding(bottom = 12.dp)) {
            ChoiceRow(TranscriptVersion.entries.reversed(), page.version, { stringResource(it.label) }, onShow)
        }
    }
}

private val TranscriptVersion.label: Int
    get() = when (this) {
        TranscriptVersion.ORIGINAL -> R.string.transcript_original
        TranscriptVersion.CORRECTED -> R.string.transcript_corrected
    }

@Composable
private fun DetailActions(viewModel: TranscriptViewModel, recording: Recording, onExport: () -> Unit) {
    val folders by viewModel.folders.collectAsStateWithLifecycle()
    val editor = viewModel.editor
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
        onDelete = { editor.moveToTrash(recording.id) },
    )
}
