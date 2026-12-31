package app.malgyeol.feature.home

import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.ReportDrawnWhen
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FabPosition
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.malgyeol.core.audio.recorder.RecorderState
import app.malgyeol.core.audio.recorder.isBusy
import app.malgyeol.core.database.RecordingEditor
import app.malgyeol.core.ui.DockSpace
import app.malgyeol.core.ui.FolderChoice
import app.malgyeol.core.ui.PanelSlice
import app.malgyeol.core.ui.ScreenPadding
import app.malgyeol.core.ui.ScrolledUnder
import app.malgyeol.core.ui.SectionTitle
import app.malgyeol.core.ui.currentLocale
import app.malgyeol.core.ui.timeText
import app.malgyeol.core.ui.toLocalDateTime
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.filterIsInstance

/** 어느 파일을 풀 수 있는지는 기기가 정하므로 종류를 더 좁히지 않는다. OGG 를 application 으로 알려 주는 앱도 있다. */
private val IMPORTABLE_TYPES = arrayOf("audio/*", "video/*", "application/ogg")

/**
 * @param onRecord 녹음 화면을 연다. 이미 녹음 중이면 그 녹음이 보인다.
 * @param onOpenFound 녹음을 열고, 찾은 말이 있는 줄로 바로 간다.
 * @param notice 목록 위에 놓을 앱의 소식. 알릴 것이 없으면 아무것도 그리지 않는다.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeRoute(
    onRecord: (folderId: Long?) -> Unit,
    onOpen: (recordingId: String) -> Unit,
    onOpenFound: (recordingId: String, lineId: Long, query: String) -> Unit,
    onExport: (recordingId: String) -> Unit,
    onTrash: () -> Unit,
    onWords: () -> Unit,
    onSettings: () -> Unit,
    notice: @Composable (Modifier) -> Unit,
    viewModel: HomeViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val searchText by viewModel.searchText.collectAsStateWithLifecycle()
    val recorderState by viewModel.recorder.state.collectAsStateWithLifecycle()
    val hasTrash by viewModel.hasTrash.collectAsStateWithLifecycle()
    val imports by viewModel.importer.queue.items.collectAsStateWithLifecycle()
    var isSearching by rememberSaveable { mutableStateOf(false) }
    var isManagingFolders by rememberSaveable { mutableStateOf(false) }
    // 찾는 동안에는 접히는 제목이 없다. 두면 안 보이는 제목이 첫 스크롤을 먹는다.
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(canScroll = { !isSearching })
    val activeId = (recorderState as? RecorderState.Active)?.recordingId
    val closeSearch = { isSearching = false; viewModel.search("") }
    val folderId = (state.filter as? HomeFilter.InFolder)?.id
    val picker = rememberLauncherForActivityResult(OpenMultipleDocuments()) { viewModel.importer.start(it, folderId) }
    val pickFiles = { picker.launch(IMPORTABLE_TYPES) }

    val list = rememberLazyListState()
    val isUnderBar by remember { derivedStateOf { list.canScrollBackward } }
    // 가져오기는 목록 맨 위에서 보인다. 아래쪽을 보던 중이면 한 번 데려가고, 다른 화면에 다녀온 뒤에는 보던 자리를 지킨다.
    val isImporting = imports.any { !it.isSettled }
    var isImportShown by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(isImporting) {
        val hasStarted = isImporting && !isImportShown
        isImportShown = isImporting
        if (hasStarted) list.animateScrollToItem(0)
    }

    // 찾는 말이 바뀌면 맨 위의 결과부터 본다. 결과를 열어 봤다 돌아왔을 때는 보던 자리를 지킨다.
    val foundQuery = state.findings?.query
    var shownQuery by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(foundQuery) {
        val isNew = foundQuery != shownQuery
        shownQuery = foundQuery
        if (isNew) list.scrollToItem(0)
    }

    // 결과를 훑기 시작하면 자판을 치운다. 화면의 절반을 가린다.
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(list, keyboard) {
        list.interactionSource.interactions.filterIsInstance<DragInteraction.Start>().collect { keyboard?.hide() }
    }

    // 찾는 동안에는 결과를 가리지 않게 비키되, 녹음 중이라는 것은 늘 보인다.
    val hasDock = !isSearching || recorderState.isBusy

    val snackbar = remember { SnackbarHostState() }
    TrashedNotice(viewModel.editor, snackbar)

    ReportDrawnWhen { state.recordings != null }
    BackHandler(isSearching, closeSearch)
    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            ScrolledUnder(isUnderBar) {
                if (isSearching) SearchBar(searchText, viewModel::search, closeSearch)
                else HomeBar(state.recordings?.size, hasCount = !state.isUntouched, hasTrash, onTrash, onWords, onSettings, scroll)
            }
        },
        floatingActionButton = {
            if (hasDock) {
                HomeDock(
                    isSearching = isSearching,
                    isRecording = recorderState.isBusy,
                    elapsed = { viewModel.recorder.meter.collectAsStateWithLifecycle().value.elapsedMillis },
                    onRecord = { onRecord(folderId) },
                    onImport = pickFiles,
                    onSearch = { isSearching = true },
                )
            }
        },
        floatingActionButtonPosition = FabPosition.Center,
        snackbarHost = { SnackbarHost(snackbar, Modifier.imePadding()) },
    ) { insets ->
        val today = LocalDate.now()
        val recordings = state.recordings
        val sections = remember(recordings, state.findings, today) {
            recordings.orEmpty().inSections(today) { it.createdAt.toLocalDateTime().toLocalDate() }
                .map { (section, items) -> section to items.toRows(state.findings) }
        }
        val folders = remember(state.folders) { state.folders.map { FolderChoice(it.id, it.name) } }
        var panelsHeight by remember { mutableIntStateOf(0) }
        // 아래쪽 여백은 목록 안에 둔다. 글이 막대와 시스템 단추 밑으로 끝까지 지나간다.
        LazyColumn(
            Modifier.fillMaxSize().padding(top = insets.calculateTopPadding()).imePadding(),
            state = list,
            contentPadding = PaddingValues(bottom = insets.calculateBottomPadding() + if (hasDock) DockSpace else ScreenPadding),
        ) {
            // 목록은 맨 위에 보이던 칸을 붙들고 있어, 그 위에 나중에 생긴 칸은 화면 밖으로 밀린다. 높이가 0 인 칸은 보이는 것으로 치지도 않는다.
            // 그래서 맨 위의 칸은 처음부터 끝까지 하나이고, 비었을 때도 높이가 있다.
            item(key = "head") {
                Column(Modifier.heightIn(min = 1.dp)) {
                    if (recordings != null && !state.isUntouched) {
                        ListTools(
                            state.filter, state.folders, state.sort,
                            onSelect = viewModel::show, onSort = viewModel::sortBy, onManage = { isManagingFolders = true },
                        )
                    }
                    Column(Modifier.onSizeChanged { panelsHeight = it.height }) {
                        // 찾는 동안에는 결과만 보인다.
                        if (!isSearching) notice(Modifier.padding(horizontal = ScreenPadding, vertical = 8.dp))
                        ImportPanel(imports, viewModel.importer.queue, onOpen)
                    }
                }
            }
            if (recordings?.isEmpty() == true) {
                item(key = "empty") {
                    val above = with(LocalDensity.current) { panelsHeight.toDp() }
                    EmptyList(state.filter, isSearching = state.findings != null, above, onImport = pickFiles)
                }
            }
            for ((section, rows) in sections) {
                item(key = section.toString()) {
                    SectionTitle(section.text(), Modifier.animateItem().padding(horizontal = ScreenPadding))
                }
                itemsIndexed(rows, key = { _, row -> row.key }, contentType = { _, row -> row::class }) { index, row ->
                    val isFirst = index == 0
                    val isLast = index == rows.lastIndex
                    val hasDivider = rows.getOrNull(index + 1) is HomeRow.Of
                    val place = Modifier.animateItem().padding(horizontal = ScreenPadding)
                    when (row) {
                        is HomeRow.Of -> {
                            val recording = row.recording
                            val isActive = recording.id == activeId
                            RecordingRow(
                                recording = recording,
                                titlePlaces = row.titlePlaces,
                                madeAt = section.rowTime(recording.createdAt),
                                speakerCount = state.speakerCounts[recording.id],
                                status = rowStatus(recording, isActive, state.processing[recording.id], state.hasModel, viewModel.canTranscribe),
                                isActive = isActive,
                                folders = folders,
                                isFirst = isFirst,
                                isLast = isLast,
                                hasDivider = hasDivider,
                                onOpen = { if (isActive) onRecord(null) else onOpen(recording.id) },
                                onExport = { onExport(recording.id) },
                                editor = viewModel.editor,
                                modifier = place,
                            )
                        }
                        is HomeRow.Line -> PanelSlice(isFirst, isLast, place, hasDivider = hasDivider) {
                            FoundLineRow(row.line, foundQuery.orEmpty(), isEnd = isLast || hasDivider) {
                                onOpenFound(row.recordingId, row.line.id, foundQuery.orEmpty())
                            }
                        }
                        is HomeRow.More -> PanelSlice(isFirst, isLast, place, hasDivider = hasDivider) {
                            MoreLinesRow(row.recording.title, row.count) { viewModel.expand(row.recording.id) }
                        }
                    }
                }
            }
        }
    }

    if (isManagingFolders) {
        FolderSheet(
            folders = state.folders,
            onCreate = viewModel::createFolder,
            onRename = viewModel::renameFolder,
            onDelete = viewModel::deleteFolder,
            onDismiss = { isManagingFolders = false },
        )
    }
}

/**
 * 어느 화면에서 지웠든 여기서 알리고 바로 되돌릴 길을 준다.
 *
 * 다른 화면으로 가면 치운다. 휴지통에서도 되살릴 수 있다. 휴대폰을 돌려 화면이 새로 만들어질 때는 이어서 알린다.
 */
@Composable
private fun TrashedNotice(editor: RecordingEditor, snackbar: SnackbarHostState) {
    val id = editor.justTrashed.collectAsStateWithLifecycle().value ?: return
    val message = stringResource(R.string.home_trashed)
    val undo = stringResource(R.string.home_trashed_undo)
    val activity = LocalActivity.current
    DisposableEffect(id) {
        onDispose { if (activity?.isChangingConfigurations != true) editor.acknowledgeTrashed(id) }
    }
    LaunchedEffect(id) {
        if (snackbar.showSnackbar(message, undo, duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed) editor.restore(id)
        editor.acknowledgeTrashed(id)
    }
}

@Composable
private fun HomeSection.text(): String = when (this) {
    HomeSection.Today -> stringResource(R.string.home_section_today)
    HomeSection.Yesterday -> stringResource(R.string.home_section_yesterday)
    is HomeSection.Month -> month.atDay(1).localized(if (isThisYear) "MMMM" else "yyyyMMMM")
}

/** 하루짜리 묶음에서는 시각이면 되지만, 달 묶음에서는 며칠인지부터 알아야 한다. */
@Composable
private fun HomeSection.rowTime(createdAt: Long): String {
    val time = createdAt.toLocalDateTime()
    return if (this is HomeSection.Month) time.toLocalDate().localized("dE") else time.timeText(currentLocale())
}

@Composable
private fun LocalDate.localized(skeleton: String): String {
    val locale = currentLocale()
    return format(DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, skeleton), locale))
}
