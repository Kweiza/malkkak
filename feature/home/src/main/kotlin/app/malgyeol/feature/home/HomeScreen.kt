package app.malgyeol.feature.home

import androidx.activity.compose.BackHandler
import androidx.activity.compose.ReportDrawnWhen
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.malgyeol.core.audio.recorder.RecorderState
import app.malgyeol.core.audio.recorder.isBusy
import app.malgyeol.core.common.clockText
import app.malgyeol.core.database.model.Folder
import app.malgyeol.core.database.model.RecordingSort
import app.malgyeol.core.ui.BackButton
import app.malgyeol.core.ui.FolderChoice
import app.malgyeol.core.ui.ScreenPadding
import app.malgyeol.core.ui.SectionTitle
import app.malgyeol.core.ui.currentLocale
import app.malgyeol.core.ui.panelSliceShape
import app.malgyeol.core.ui.tabular
import app.malgyeol.core.ui.toLocalDateTime
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import app.malgyeol.core.ui.R as UiR

/** 어느 파일을 풀 수 있는지는 기기가 정하므로 종류를 더 좁히지 않는다. OGG 를 application 으로 알려 주는 앱도 있다. */
private val IMPORTABLE_TYPES = arrayOf("audio/*", "video/*", "application/ogg")

/** @param onRecord 녹음 화면을 연다. 이미 녹음 중이면 그 녹음이 보인다. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeRoute(
    onRecord: (folderId: Long?) -> Unit,
    onOpen: (recordingId: String) -> Unit,
    onExport: (recordingId: String) -> Unit,
    onSettings: () -> Unit,
    viewModel: HomeViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val recorderState by viewModel.recorder.state.collectAsStateWithLifecycle()
    val imports by viewModel.importer.queue.items.collectAsStateWithLifecycle()
    var isSearching by rememberSaveable { mutableStateOf(false) }
    var isManagingFolders by rememberSaveable { mutableStateOf(false) }
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val activeId = (recorderState as? RecorderState.Active)?.recordingId
    val closeSearch = { isSearching = false; viewModel.search("") }
    val folderId = (state.filter as? HomeFilter.InFolder)?.id
    val picker = rememberLauncherForActivityResult(OpenMultipleDocuments()) { viewModel.importer.start(it, folderId) }
    val pickFiles = { picker.launch(IMPORTABLE_TYPES) }

    ReportDrawnWhen { state.recordings != null }
    BackHandler(isSearching, closeSearch)
    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            if (isSearching) {
                SearchBar(state.searchText, viewModel::search, closeSearch)
            } else {
                HomeBar(state.sort, viewModel::sortBy, onImport = pickFiles, onSearch = { isSearching = true }, onSettings, scroll)
            }
        },
        bottomBar = {
            RecordBar(
                isRecording = recorderState.isBusy,
                elapsed = { viewModel.recorder.meter.collectAsStateWithLifecycle().value.elapsedMillis },
                onClick = { onRecord(folderId) },
            )
        },
    ) { insets ->
        Column(Modifier.fillMaxSize().padding(insets)) {
            Filters(state.filter, state.folders, viewModel::show, onManage = { isManagingFolders = true })
            ImportPanel(imports, viewModel.importer.queue, onOpen)
            val recordings = state.recordings ?: return@Column
            if (recordings.isEmpty()) {
                EmptyList(state.isNarrowed, onImport = pickFiles)
                return@Column
            }
            val today = LocalDate.now()
            val sections = remember(recordings, today) {
                recordings.inSections(today) { it.createdAt.toLocalDateTime().toLocalDate() }
            }
            val folders = remember(state.folders) { state.folders.map { FolderChoice(it.id, it.name) } }
            LazyColumn(contentPadding = PaddingValues(start = ScreenPadding, end = ScreenPadding, bottom = 24.dp)) {
                sections.forEach { (section, items) ->
                    item(key = section.toString()) { SectionTitle(section.text(), Modifier.animateItem()) }
                    itemsIndexed(items, key = { _, item -> item.id }) { index, recording ->
                        RecordingRow(
                            recording = recording,
                            status = rowStatus(
                                recording, recording.id == activeId, state.processing[recording.id], state.hasModel,
                            ),
                            isActive = recording.id == activeId,
                            folders = folders,
                            shape = panelSliceShape(index == 0, index == items.lastIndex),
                            hasDivider = index < items.lastIndex,
                            onOpen = {
                                if (recording.id == activeId) onRecord(null) else onOpen(recording.id)
                            },
                            onExport = { onExport(recording.id) },
                            editor = viewModel.editor,
                            modifier = Modifier.animateItem(),
                        )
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

@Composable
private fun HomeSection.text(): String = when (this) {
    HomeSection.Today -> stringResource(R.string.home_section_today)
    HomeSection.Yesterday -> stringResource(R.string.home_section_yesterday)
    is HomeSection.Month -> {
        val locale = currentLocale()
        val pattern = android.text.format.DateFormat.getBestDateTimePattern(locale, if (isThisYear) "MMMM" else "yyyyMMMM")
        month.format(DateTimeFormatter.ofPattern(pattern, locale))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HomeBar(
    sort: RecordingSort,
    onSort: (RecordingSort) -> Unit,
    onImport: () -> Unit,
    onSearch: () -> Unit,
    onSettings: () -> Unit,
    scroll: TopAppBarScrollBehavior,
) {
    LargeTopAppBar(
        title = { Text(stringResource(R.string.home_title)) },
        actions = {
            IconButton(onImport) {
                Icon(painterResource(UiR.drawable.ic_download), stringResource(R.string.home_import))
            }
            IconButton(onSearch) {
                Icon(painterResource(UiR.drawable.ic_search), stringResource(R.string.home_search))
            }
            SortButton(sort, onSort)
            IconButton(onSettings) {
                Icon(painterResource(UiR.drawable.ic_settings), stringResource(R.string.home_settings))
            }
        },
        scrollBehavior = scroll,
        colors = TopAppBarDefaults.topAppBarColors(scrolledContainerColor = MaterialTheme.colorScheme.surface),
    )
}

@Composable
private fun SortButton(sort: RecordingSort, onSort: (RecordingSort) -> Unit) {
    var isOpen by remember { mutableStateOf(false) }
    Box {
        IconButton({ isOpen = true }) {
            Icon(painterResource(UiR.drawable.ic_sort), stringResource(R.string.home_sort))
        }
        DropdownMenu(isOpen, { isOpen = false }, shape = MaterialTheme.shapes.medium) {
            RecordingSort.entries.forEach { option ->
                val label = when (option) {
                    RecordingSort.NEWEST -> R.string.home_sort_newest
                    RecordingSort.OLDEST -> R.string.home_sort_oldest
                }
                DropdownMenuItem(
                    text = { Text(stringResource(label)) },
                    trailingIcon = {
                        if (option == sort) Icon(painterResource(UiR.drawable.ic_check), contentDescription = null)
                    },
                    onClick = { isOpen = false; onSort(option) },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchBar(text: String, onChange: (String) -> Unit, onClose: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    TopAppBar(
        title = {
            TextField(
                value = text,
                onValueChange = onChange,
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
                placeholder = { Text(stringResource(R.string.home_search)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                textStyle = MaterialTheme.typography.bodyLarge,
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
            )
        },
        navigationIcon = { BackButton(onClose, stringResource(R.string.home_search_close)) },
        actions = {
            if (text.isNotEmpty()) {
                IconButton({ onChange("") }) {
                    Icon(painterResource(UiR.drawable.ic_close), stringResource(R.string.home_search_clear))
                }
            }
        },
    )
}

@Composable
private fun Filters(selected: HomeFilter, folders: List<Folder>, onSelect: (HomeFilter) -> Unit, onManage: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = ScreenPadding),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        @Composable
        fun chip(filter: HomeFilter, text: String) = FilterChip(
            selected = filter == selected,
            onClick = { onSelect(filter) },
            label = { Text(text) },
            shape = CircleShape,
        )
        chip(HomeFilter.All, stringResource(R.string.home_filter_all))
        chip(HomeFilter.Favorites, stringResource(R.string.home_filter_favorites))
        folders.forEach { chip(HomeFilter.InFolder(it.id), it.name) }
        IconButton(onManage) {
            Icon(painterResource(UiR.drawable.ic_folder), stringResource(R.string.home_folder_manage))
        }
    }
}

@Composable
private fun EmptyList(isNarrowed: Boolean, onImport: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = 40.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val muted = MaterialTheme.colorScheme.onSurfaceVariant
        if (isNarrowed) {
            Text(stringResource(R.string.home_empty_filtered), color = muted, style = MaterialTheme.typography.bodyLarge)
        } else {
            Text(stringResource(R.string.home_empty_title), style = MaterialTheme.typography.titleLarge)
            Text(
                stringResource(R.string.home_empty_body),
                color = muted, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge,
            )
            TextButton(onImport) { Text(stringResource(R.string.home_empty_import)) }
        }
    }
}

/** 엄지가 닿는 자리에 늘 있는 녹음 단추. 녹음 중에는 시간을 보여 주고 녹음 화면으로 돌아가게 한다. */
@Composable
private fun RecordBar(isRecording: Boolean, elapsed: @Composable () -> Long, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier.fillMaxWidth().background(colors.surface).navigationBarsPadding().padding(vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (!isRecording) {
            FilledIconButton(
                onClick,
                Modifier.size(72.dp),
                shape = CircleShape,
                colors = IconButtonDefaults.filledIconButtonColors(colors.tertiary, colors.onTertiary),
            ) { Icon(painterResource(UiR.drawable.ic_mic_fill), stringResource(R.string.home_record), Modifier.size(32.dp)) }
            return@Box
        }
        Surface(onClick, shape = CircleShape, color = colors.tertiary, contentColor = colors.onTertiary) {
            Row(
                Modifier.height(72.dp).padding(horizontal = 28.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(colors.onTertiary))
                Text(clockText(elapsed()), style = MaterialTheme.typography.titleLarge.tabular)
                Text(stringResource(R.string.home_recording_open), style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}
