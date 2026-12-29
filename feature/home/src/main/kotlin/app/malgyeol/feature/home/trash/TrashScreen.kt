package app.malgyeol.feature.home.trash

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.malgyeol.core.database.RecordingEditor
import app.malgyeol.core.database.Trash
import app.malgyeol.core.database.model.RecordingState
import app.malgyeol.core.database.model.TrashedRecording
import app.malgyeol.core.database.model.totalBytes
import app.malgyeol.core.ui.AppMenu
import app.malgyeol.core.ui.DestructiveDialog
import app.malgyeol.core.ui.MenuItem
import app.malgyeol.core.ui.Note
import app.malgyeol.core.ui.PageFrame
import app.malgyeol.core.ui.PanelPadding
import app.malgyeol.core.ui.PanelSlice
import app.malgyeol.core.ui.ScreenPadding
import app.malgyeol.core.ui.durationText
import app.malgyeol.core.ui.sizeText
import app.malgyeol.core.ui.tabular
import app.malgyeol.feature.home.R
import app.malgyeol.feature.home.factsText
import app.malgyeol.feature.home.unbroken
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import app.malgyeol.core.ui.R as UiR

@HiltViewModel
internal class TrashViewModel @Inject constructor(trash: Trash, val editor: RecordingEditor) : ViewModel() {
    /** 아직 읽지 못했으면 null. */
    val items: StateFlow<List<TrashedRecording>?> = trash.observe().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
}

/** 지운 녹음을 되살리거나 완전히 지운다. 되돌릴 수 없는 일만 묻는다. */
@Composable
fun TrashRoute(onClose: () -> Unit) {
    val viewModel = hiltViewModel<TrashViewModel>()
    val items by viewModel.items.collectAsStateWithLifecycle()
    val shown = items.orEmpty()
    var deletingId by rememberSaveable { mutableStateOf<String?>(null) }
    var isEmptying by rememberSaveable { mutableStateOf(false) }

    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val restored = stringResource(R.string.trash_restored)
    val restore = { id: String ->
        scope.launch {
            // 적지 못했으면 앱이 따로 알린다. 되살리지 못한 것을 되살렸다고 하지 않는다.
            if (!viewModel.editor.restore(id)) return@launch
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(restored)
        }
        Unit
    }

    val list = rememberLazyListState()
    PageFrame(
        stringResource(R.string.trash_title), isScrolled = list.canScrollBackward, onClose,
        actions = { if (shown.isNotEmpty()) TextButton({ isEmptying = true }) { Text(stringResource(R.string.trash_empty)) } },
        snackbar = { SnackbarHost(snackbar) },
    ) { insets ->
        LazyColumn(
            Modifier.fillMaxSize().padding(insets), list,
            contentPadding = PaddingValues(start = ScreenPadding, end = ScreenPadding, bottom = 24.dp),
        ) {
            if (items != null) {
                item(key = "note") {
                    Note(
                        if (shown.isEmpty()) stringResource(R.string.trash_nothing, Trash.KEPT_DAYS)
                        else stringResource(R.string.trash_note, shown.size, LocalResources.current.sizeText(shown.totalBytes), Trash.KEPT_DAYS),
                    )
                }
            }
            itemsIndexed(shown, key = { _, item -> item.recording.id }) { i, item ->
                PanelSlice(isFirst = i == 0, isLast = i == shown.lastIndex, Modifier.animateItem()) {
                    TrashedRow(item, onRestore = { restore(item.recording.id) }, onDelete = { deletingId = item.recording.id })
                }
            }
        }
    }

    shown.find { it.recording.id == deletingId }?.recording?.let { recording ->
        DestructiveDialog(
            stringResource(R.string.trash_delete_title), stringResource(R.string.trash_delete_body, recording.title),
            stringResource(R.string.trash_delete), onConfirm = { viewModel.editor.deleteForever(recording.id) }, onDismiss = { deletingId = null },
        )
    }
    if (isEmptying) {
        DestructiveDialog(
            stringResource(R.string.trash_empty_title), stringResource(R.string.trash_empty_body, shown.size),
            stringResource(R.string.trash_empty), onConfirm = viewModel.editor::emptyTrash, onDismiss = { isEmptying = false },
        )
    }
}

/** 줄 어디를 눌러도 메뉴가 열린다. 되살리기와 완전히 지우기를 글로 적어야 잘못 누르지 않는다. */
@Composable
private fun TrashedRow(item: TrashedRecording, onRestore: () -> Unit, onDelete: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val recording = item.recording
    var isMenuOpen by rememberSaveable { mutableStateOf(false) }
    Row(
        Modifier
            .clickable(onClickLabel = stringResource(UiR.string.ui_more_open, recording.title), role = Role.Button) { isMenuOpen = true }
            .heightIn(min = 76.dp)
            .padding(start = PanelPadding, top = 12.dp, bottom = 12.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(recording.title, style = MaterialTheme.typography.titleMedium)
            Text(
                factsText(
                    durationText(recording.durationMillis).unbroken().takeIf { recording.state == RecordingState.SAVED },
                    LocalResources.current.sizeText(item.sizeBytes).unbroken(),
                    stringResource(R.string.trash_days_left, item.daysLeft).unbroken(),
                ),
                Modifier.padding(top = 2.dp),
                style = MaterialTheme.typography.bodyMedium.tabular,
                color = muted,
            )
        }
        Box {
            Icon(painterResource(UiR.drawable.ic_more), contentDescription = null, tint = muted)
            AppMenu(isMenuOpen, onDismiss = { isMenuOpen = false }) {
                MenuItem(stringResource(R.string.trash_restore), { isMenuOpen = false; onRestore() }, UiR.drawable.ic_restore)
                MenuItem(stringResource(R.string.trash_delete), { isMenuOpen = false; onDelete() }, UiR.drawable.ic_delete_forever, isDestructive = true)
            }
        }
    }
}
