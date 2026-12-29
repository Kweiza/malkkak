package app.malgyeol.core.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics

data class FolderChoice(val id: Long, val name: String)

private enum class OpenDialog { RENAME, MOVE, DELETE }

/** 녹음 하나의 「더 보기」 단추와 거기서 열리는 대화상자. 목록과 재생 화면이 함께 쓴다. */
@Composable
fun RecordingMenu(
    title: String,
    isFavorite: Boolean,
    folderId: Long?,
    folders: List<FolderChoice>,
    onRename: (String) -> Unit,
    onFavorite: (Boolean) -> Unit,
    onMove: (folderId: Long?) -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var isMenuOpen by rememberSaveable { mutableStateOf(false) }
    var dialog by rememberSaveable { mutableStateOf<OpenDialog?>(null) }
    val close = { dialog = null }

    Box(modifier) {
        // 목록에서는 줄마다 같은 단추가 있다. 무엇의 메뉴인지는 누르면 하는 일로 읽어 준다.
        val open = stringResource(R.string.ui_more_open, title)
        IconButton(onClick = { isMenuOpen = true }, Modifier.semantics { onClick(open, action = null) }) {
            Icon(painterResource(R.drawable.ic_more), stringResource(R.string.ui_more), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        AppMenu(isMenuOpen, onDismiss = { isMenuOpen = false }) {
            @Composable
            fun item(@DrawableRes icon: Int, text: String, isDestructive: Boolean = false, onClick: () -> Unit) = MenuItem(
                text, onClick = { isMenuOpen = false; onClick() }, icon = icon, isDestructive = isDestructive,
            )
            item(R.drawable.ic_edit, stringResource(R.string.ui_rename)) { dialog = OpenDialog.RENAME }
            item(
                if (isFavorite) R.drawable.ic_star_fill else R.drawable.ic_star,
                stringResource(if (isFavorite) R.string.ui_favorite_remove else R.string.ui_favorite_add),
            ) { onFavorite(!isFavorite) }
            item(R.drawable.ic_folder_move, stringResource(R.string.ui_folder_move)) { dialog = OpenDialog.MOVE }
            item(R.drawable.ic_upload, stringResource(R.string.ui_export), onClick = onExport)
            item(R.drawable.ic_delete, stringResource(R.string.ui_delete), isDestructive = true) { dialog = OpenDialog.DELETE }
        }
    }

    when (dialog) {
        OpenDialog.RENAME -> NameDialog(
            title = stringResource(R.string.ui_rename),
            initial = title,
            onSave = { onRename(it); close() },
            onDismiss = close,
        )
        OpenDialog.MOVE -> FolderDialog(folderId, folders, onSelect = { onMove(it); close() }, onDismiss = close)
        OpenDialog.DELETE -> DestructiveDialog(
            title = stringResource(R.string.ui_delete_recording_title),
            body = stringResource(R.string.ui_delete_recording_body, title),
            action = stringResource(R.string.ui_delete),
            onConfirm = onDelete,
            onDismiss = close,
        )
        null -> Unit
    }
}

@Composable
private fun FolderDialog(
    selected: Long?,
    folders: List<FolderChoice>,
    onSelect: (Long?) -> Unit,
    onDismiss: () -> Unit,
) {
    AppDialog(stringResource(R.string.ui_folder_move), onDismiss, confirm = null, dismiss = cancelAction(onDismiss)) {
        Column(Modifier.selectableGroup()) {
            RadioRow(stringResource(R.string.ui_folder_none), null, selected == null, inset = SheetPadding) { onSelect(null) }
            folders.forEach { RadioRow(it.name, null, selected == it.id, inset = SheetPadding) { onSelect(it.id) } }
        }
    }
}
