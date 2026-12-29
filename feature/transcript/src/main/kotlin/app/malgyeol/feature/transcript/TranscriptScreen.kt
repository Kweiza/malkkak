package app.malgyeol.feature.transcript

import android.content.ClipData
import android.content.ClipDescription
import android.os.PersistableBundle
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.malgyeol.core.database.RecordingEditor
import app.malgyeol.core.database.model.Folder
import app.malgyeol.core.database.model.ProcessingStatus
import app.malgyeol.core.database.model.Recording
import app.malgyeol.core.database.model.RecordingDetail
import app.malgyeol.core.database.model.RecordingState
import app.malgyeol.core.database.model.TranscriptEdit
import app.malgyeol.core.database.model.TranscriptLine
import app.malgyeol.core.database.model.TranscriptVersion
import app.malgyeol.core.database.model.UndoResult
import app.malgyeol.core.database.model.lines
import app.malgyeol.core.database.model.person
import app.malgyeol.core.processing.StartChoice
import app.malgyeol.core.processing.speakerCountText
import app.malgyeol.core.ui.ActionChip
import app.malgyeol.core.ui.BackButton
import app.malgyeol.core.ui.ChoiceRow
import app.malgyeol.core.ui.DestructiveDialog
import app.malgyeol.core.ui.FolderChoice
import app.malgyeol.core.ui.NoticeDialog
import app.malgyeol.core.ui.Panel
import app.malgyeol.core.ui.PanelPadding
import app.malgyeol.core.ui.RecordingMenu
import app.malgyeol.core.ui.ScreenPadding
import app.malgyeol.core.ui.ScrolledUnder
import app.malgyeol.core.ui.SectionTitle
import app.malgyeol.core.ui.TitleAndDescription
import app.malgyeol.feature.transcript.dictionary.DictionaryScreen
import app.malgyeol.feature.transcript.dictionary.OpenRecording
import app.malgyeol.feature.transcript.playback.RepeatRange
import kotlinx.coroutines.launch
import app.malgyeol.core.ui.R as UiR

/** 목록 위에 여는 화면. */
private enum class Opened { NOTHING, EDITOR, HISTORY, DICTIONARY }

/** @param found 있으면 이 줄을 보이고 재생 위치도 거기 둔다. */
@Composable
fun TranscriptRoute(recordingId: String, found: FoundPlace?, onClose: () -> Unit, onExport: () -> Unit, onOpenModels: () -> Unit) {
    val viewModel = hiltViewModel<TranscriptViewModel, TranscriptViewModel.Factory>(key = recordingId) {
        it.create(recordingId, found)
    }
    val detail by viewModel.detail.collectAsStateWithLifecycle()
    val page by viewModel.page.collectAsStateWithLifecycle()
    val edits by viewModel.edits.collectAsStateWithLifecycle()
    val playback by viewModel.player.state.collectAsStateWithLifecycle()
    var opened by rememberSaveable { mutableStateOf(Opened.NOTHING) }
    var openedLine by rememberSaveable { mutableStateOf<Long?>(null) }
    val open = { it: Opened, lineId: Long? -> openedLine = lineId; opened = it }
    val back = { opened = Opened.NOTHING }
    val snackbar = remember { SnackbarHostState() }
    val list = rememberLazyListState()
    EditNotices(viewModel, snackbar)

    if (detail == DetailState.Deleted) LaunchedEffect(Unit) { onClose() }
    val shown = (detail as? DetailState.Shown)?.detail
    when (opened) {
        Opened.NOTHING -> ReadingScreen(viewModel, shown, page, edits, list, snackbar, onClose, onExport, onOpenModels, open)
        Opened.EDITOR -> {
            // 다시 켜진 앱은 전사를 아직 읽지 못했을 수 있다.
            val line = page?.line(openedLine) ?: return
            LineEditor(
                line,
                isRepeating = playback.isPlaying && playback.repeat != null,
                onListen = { if (it) viewModel.player.playRepeating(line.range()) else viewModel.player.run { stopRepeating(); pause() } },
                onSave = { viewModel.setText(line.id, it) },
                onSplit = { viewModel.split(line.id, it) },
                onClose = { viewModel.player.stopRepeating(); back() },
            )
        }
        Opened.HISTORY -> HistoryScreen(
            edits = openedLine.let { id -> if (id == null) edits else edits.filter { edit -> edit.change.lines.any { it.lineId == id } } },
            snackbar, viewModel::undo, back,
        )
        Opened.DICTIONARY -> DictionaryScreen(OpenRecording(page?.lines.orEmpty(), shown?.recording?.folderId, viewModel::replaceTerms), back)
    }
}

private fun TranscriptLine.range() = RepeatRange(startMillis, endMillis)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReadingScreen(
    viewModel: TranscriptViewModel,
    shown: RecordingDetail?,
    page: TranscriptPage?,
    edits: List<TranscriptEdit>,
    list: LazyListState,
    snackbar: SnackbarHostState,
    onClose: () -> Unit,
    onExport: () -> Unit,
    onOpenModels: () -> Unit,
    onOpen: (Opened, Long?) -> Unit,
) {
    val folders by viewModel.folders.collectAsStateWithLifecycle()
    val playback by viewModel.player.state.collectAsStateWithLifecycle()
    val waveform by viewModel.waveform.collectAsStateWithLifecycle()
    val isRecorderBusy by viewModel.isRecorderBusy.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()
    val hasModel by viewModel.hasModel.collectAsStateWithLifecycle()
    val hasSpeakerModel by viewModel.hasSpeakerModel.collectAsStateWithLifecycle()
    val wantsSpeakers by viewModel.wantsSpeakers.collectAsStateWithLifecycle()
    val defaultStyle by viewModel.defaultStyle.collectAsStateWithLifecycle()
    val wordCount by viewModel.wordCount.collectAsStateWithLifecycle()
    val query by viewModel.query.collectAsStateWithLifecycle()
    val matches by viewModel.matches.collectAsStateWithLifecycle()
    val arrival by viewModel.arrival.collectAsStateWithLifecycle()
    val selection by viewModel.selection.collectAsStateWithLifecycle()
    var isRestarting by rememberSaveable { mutableStateOf(false) }
    val isSeparatingAsked by viewModel.isSeparatingAsked.collectAsStateWithLifecycle()
    var startingWithoutSpeakers by rememberSaveable { mutableStateOf<StartChoice?>(null) }
    var isSplitExplained by rememberSaveable { mutableStateOf(false) }
    var isSpeakersOpen by rememberSaveable { mutableStateOf(false) }
    var deletingMemo by rememberSaveable { mutableStateOf<Long?>(null) }
    var sheetLine by rememberSaveable { mutableStateOf<Long?>(null) }
    var openedWord by rememberSaveable { mutableStateOf<Int?>(null) }
    var wordsOf by rememberSaveable { mutableStateOf<String?>(null) }
    var pickingFor by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var movedTo by rememberSaveable(query) { mutableStateOf<Int?>(null) }
    // 찾아 들어온 자리에서 이어 찾는다.
    val chosenMatch = movedTo ?: maxOf(matches.indexOf(arrival), 0)

    val rows = remember(page, selection?.speakerId) {
        val only = selection?.speakerId
        page?.rows.orEmpty().let { rows -> if (only == null) rows else rows.filter { it.line.speaker.person?.id == only } }
    }
    // 글이 다 있어도 화자를 나누는 동안에는 고치지 못한다. 다 나누면 지워질 것을 새로 적게 된다.
    val isWorking = status.let { it is ProcessingStatus.Unfinished && !it.waitsForUser }
    val position = viewModel.player.position.collectAsStateWithLifecycle()
    // 자주 바뀌는 위치를 여기서 읽지 않는다. 들리는 낱말이 바뀔 때만, 그 줄만 다시 그린다.
    val playing = remember(rows, selection == null) {
        derivedStateOf { if (selection == null && position.value > 0) rows.playingAt(position.value) else null }
    }
    val follower = rememberFollower(list, FIRST_ROW, playing)
    val isUnderBar by remember { derivedStateOf { list.canScrollBackward } }
    var titleHeight by remember { mutableIntStateOf(Int.MAX_VALUE) }
    // 큰 제목이 막대 밑으로 다 들어간 뒤에 막대가 이름을 이어받는다.
    val isTitleGone by remember { derivedStateOf { list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset >= titleHeight } }
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboard.current
    val playFrom = { millis: Long ->
        if (!isRecorderBusy) {
            follower.resume()
            viewModel.player.playFrom(millis)
        }
    }
    val start = { choice: StartChoice -> if (wantsSpeakers && hasSpeakerModel == false) startingWithoutSpeakers = choice else viewModel.transcribe(choice) }
    LaunchedEffect(arrival) {
        val match = arrival?.takeIf { !viewModel.hasArrived } ?: return@LaunchedEffect
        val row = rows.getOrNull(match.row) ?: return@LaunchedEffect
        viewModel.hasArrived = true
        viewModel.player.startAt(row.startOf(match.start))
        follower.jumpTo(match.row)
    }
    LaunchedEffect(matches, chosenMatch) {
        val match = matches.getOrNull(chosenMatch) ?: return@LaunchedEffect
        follower.stop()
        follower.jumpTo(match.row)
    }

    Scaffold(
        topBar = {
            ScrolledUnder(isUnderBar) {
                val finding = query
                val selecting = selection
                when {
                    selecting != null -> SelectionBar(
                        selecting.lineIds.size,
                        onChangeSpeaker = { pickingFor = selecting.lineIds },
                        onClose = { viewModel.selection.value = null },
                    )
                    finding != null -> SearchBar(
                        finding, matches.size, chosenMatch,
                        onQuery = { viewModel.query.value = it },
                        onMove = { if (matches.isNotEmpty()) movedTo = (chosenMatch + it).mod(matches.size) },
                        onClose = viewModel::closeSearch,
                    )
                    else -> TopAppBar(
                        title = {
                            AnimatedVisibility(isTitleGone, enter = fadeIn(), exit = fadeOut()) {
                                Text(shown?.recording?.title.orEmpty(), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        },
                        navigationIcon = { BackButton(onClose) },
                        actions = {
                            if (rows.isNotEmpty()) {
                                IconButton(viewModel::openSearch) {
                                    Icon(painterResource(UiR.drawable.ic_search), stringResource(R.string.transcript_search))
                                }
                            }
                            if (shown != null) DetailActions(shown.recording, folders, viewModel.editor, onExport)
                        },
                    )
                }
            }
        },
        bottomBar = {
            if (shown != null) {
                PlayerBar(
                    state = playback,
                    positions = viewModel.player.position,
                    waveform = waveform,
                    detail = shown,
                    isBlocked = isRecorderBusy,
                    onPlayOrPause = { viewModel.player.playOrPause() },
                    onSeek = { follower.resume(); viewModel.player.seekTo(it) },
                    onSpeed = viewModel.player::setSpeed,
                    onRepeat = viewModel.player::nextRepeat,
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { insets ->
        if (shown == null) return@Scaffold
        Box(Modifier.fillMaxSize().padding(insets)) {
            val actions = LineActions(
                onPlayFrom = playFrom,
                onMore = { sheetLine = it.id },
                onToggle = { line ->
                    val now = selection ?: LineSelection()
                    viewModel.selection.value =
                        now.copy(lineIds = if (line.id in now.lineIds) now.lineIds - line.id else now.lineIds + line.id)
                },
                onWord = { openedWord = it.id },
                onWords = { wordsOf = it.key },
            )
            val shownMatches = if (query == null) listOfNotNull(arrival) else matches
            val marks = LineMarks(
                playing, remember(shownMatches) { shownMatches.groupBy { it.row } },
                chosenMatch = if (query == null) arrival else matches.getOrNull(chosenMatch),
            )
            val canEdit = page?.isEditable == true && !isWorking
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
                            onOpen = { playFrom(it.positionMillis) }, onDelete = { if (it.text == null) viewModel.editor.deleteMarker(it.id) else deletingMemo = it.id },
                        )
                        val known = status
                        if (known != null && page != null && shown.recording.state == RecordingState.SAVED) {
                            // 글이 있으면 그것이 전사인 줄 안다. 이름 없이 바로 시작한다.
                            if (page.rows.isEmpty()) SectionTitle(stringResource(R.string.transcript_section_text)) else Spacer(Modifier.height(12.dp))
                            ProcessingPanel(
                                status = known,
                                hasModel = hasModel ?: return@Column,
                                hasSpeakerModel = hasSpeakerModel ?: return@Column,
                                defaultStyle = defaultStyle,
                                wordCount = wordCount,
                                onStart = start,
                                onStop = viewModel::stopProcessing,
                                onResume = viewModel::resumeProcessing,
                                onSeparateSpeakers = viewModel::separateSpeakers,
                                onOpenModels = onOpenModels,
                            )
                            if (known is ProcessingStatus.Done && page.rows.isEmpty()) {
                                Panel { TitleAndDescription(stringResource(R.string.transcript_no_speech), null, Modifier.padding(PanelPadding)) }
                            }
                            if (page.rows.isNotEmpty()) {
                                TranscriptTools(page, edits, canEdit, viewModel::show, onSpeakers = { isSpeakersOpen = true }, onOpen)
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
                val known = status
                if (page != null && known != null && known != ProcessingStatus.None && selection == null && !isWorking) {
                    item(key = "restart") {
                        TextButton({ isRestarting = true }, Modifier.fillMaxWidth().padding(top = 4.dp)) {
                            Text(stringResource(R.string.transcript_restart))
                        }
                    }
                }
            }
            val isAway by remember(playing, follower) { derivedStateOf { !follower.isOn && playing.value != null } }
            if (isAway && query == null) {
                Button(follower::start, Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp)) {
                    Text(stringResource(R.string.transcript_follow))
                }
            }
        }
    }

    if (isRestarting) RestartDialog(defaultStyle, wordCount, onRestart = start, onDismiss = { isRestarting = false })
    startingWithoutSpeakers?.let { choice ->
        NoSpeakerModelDialog(onStart = { viewModel.transcribe(choice) }, onOpenModels, onDismiss = { startingWithoutSpeakers = null })
    }
    if (isSeparatingAsked) {
        DestructiveDialog(
            stringResource(R.string.transcript_separate_title), stringResource(R.string.transcript_separate_body),
            stringResource(R.string.transcript_separate_action), onConfirm = viewModel::separateSpeakersAnyway, onDismiss = { viewModel.isSeparatingAsked.value = false },
        )
    }
    shown?.markers?.find { it.id == deletingMemo }?.let { memo ->
        DestructiveDialog(
            stringResource(R.string.transcript_memo_delete_title), stringResource(R.string.transcript_memo_delete_body, memo.text.orEmpty()),
            stringResource(UiR.string.ui_delete), onConfirm = { viewModel.editor.deleteMarker(memo.id) }, onDismiss = { deletingMemo = null },
        )
    }
    if (isSplitExplained) {
        NoticeDialog(
            stringResource(R.string.transcript_speaker_split), stringResource(R.string.transcript_speaker_split_how),
        ) { isSplitExplained = false }
    }
    if (page == null) return
    if (isSpeakersOpen) {
        SpeakersSheet(
            page, viewModel::renameSpeaker, viewModel::mergeSpeakers, viewModel::unmergeSpeaker,
            onSplit = { viewModel.selection.value = LineSelection(speakerId = it.id); isSplitExplained = true },
            onDismiss = { isSpeakersOpen = false },
        )
    }
    if (pickingFor.isNotEmpty()) {
        SpeakerPickSheet(
            stringResource(R.string.transcript_speaker_pick, pickingFor.size),
            page.transcript.speakers,
            canRestore = pickingFor.any { page.line(it)?.isSpeakerEdited == true },
            onPick = { viewModel.setSpeaker(pickingFor, it); viewModel.selection.value = null },
            onDismiss = { pickingFor = emptySet() },
        )
    }
    page.rows.find { it.key == wordsOf }?.let { row ->
        WordsSheet(row, onChoose = { openedWord = it.id }, onDismiss = { wordsOf = null })
    }
    openedWord?.let { id ->
        val (row, word) = page.rows.firstNotNullOfOrNull { row -> row.words.find { it.change.id == id }?.let { row to it } } ?: return@let
        WordSheet(
            row, word, page.countOf(word.change.word), canEdit = page.isEditable && row.line.isEditable && !isWorking,
            onPlay = { playFrom(row.startOf(word.start)) }, onRevert = viewModel::revertWords, onDismiss = { openedWord = null },
        )
    }
    val line = page.line(sheetLine) ?: return
    LineSheet(line, canEdit = page.isEditable && line.isEditable && !isWorking, onDismiss = { sheetLine = null }, onChoose = { task ->
        when (task) {
            LineTask.EDIT -> onOpen(Opened.EDITOR, line.id)
            LineTask.HISTORY -> onOpen(Opened.HISTORY, line.id)
            LineTask.SPEAKER -> pickingFor = setOf(line.id)
            LineTask.SELECT -> viewModel.selection.value = LineSelection(setOf(line.id))
            LineTask.RESTORE -> viewModel.setText(line.id, null)
            LineTask.BOOKMARK -> viewModel.addBookmark(line.startMillis)
            LineTask.REPEAT -> if (!isRecorderBusy) { follower.resume(); viewModel.player.playRepeating(line.range()) }
            LineTask.COPY -> scope.launch { clipboard.setClipEntry(line.toClip()) }
        }
    })
}

/** 전사의 첫 칸이 목록에서 몇 번째 항목인가. 그 앞에는 제목과 도구가 든 항목 하나뿐이다. */
private const val FIRST_ROW = 1

/** 회의 내용이 복사 알림의 미리보기에 드러나지 않게 한다. */
private fun TranscriptLine.toClip() = ClipEntry(
    ClipData.newPlainText("", text).apply {
        description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
    },
)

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

/** 고친 것을 알리고 바로 되돌릴 길을 준다. */
@Composable
private fun EditNotices(viewModel: TranscriptViewModel, snackbar: SnackbarHostState) {
    val notice by viewModel.notice.collectAsStateWithLifecycle()
    val shown = notice ?: return
    val undo = stringResource(R.string.transcript_undo)
    val message = stringResource(
        when (shown) {
            is EditNotice.Done -> shown.kind.message
            is EditNotice.Undone -> when (shown.result) {
                UndoResult.ALL -> R.string.transcript_undo_all
                UndoResult.PARTLY -> R.string.transcript_undo_partly
                UndoResult.NOTHING -> R.string.transcript_undo_nothing
            }
        },
    )
    LaunchedEffect(shown) {
        val result = snackbar.showSnackbar(message, undo.takeIf { shown is EditNotice.Done }, duration = SnackbarDuration.Long)
        if (result == SnackbarResult.ActionPerformed && shown is EditNotice.Done) viewModel.undo(shown.editId)
        viewModel.notice.compareAndSet(shown, null)
    }
}

private val DoneKind.message: Int
    get() = when (this) {
        DoneKind.TEXT -> R.string.transcript_done_text
        DoneKind.TERMS -> R.string.transcript_done_terms
        DoneKind.REVERTED -> R.string.transcript_done_reverted
        DoneKind.SPEAKER -> R.string.transcript_done_speaker
        DoneKind.SPLIT -> R.string.transcript_done_split
        DoneKind.RENAME -> R.string.transcript_done_rename
        DoneKind.MERGE -> R.string.transcript_done_merge
        DoneKind.UNMERGE -> R.string.transcript_done_unmerge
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
        onDelete = { editor.moveToTrash(recording.id) },
    )
}
