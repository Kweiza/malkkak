package app.malgyeol.core.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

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
        IconButton(onClick = { isMenuOpen = true }) {
            Icon(painterResource(R.drawable.ic_more), stringResource(R.string.ui_more))
        }
        DropdownMenu(isMenuOpen, onDismissRequest = { isMenuOpen = false }, shape = MaterialTheme.shapes.medium) {
            @Composable
            fun item(@DrawableRes icon: Int, text: String, onClick: () -> Unit) = DropdownMenuItem(
                text = { Text(text) },
                leadingIcon = { Icon(painterResource(icon), contentDescription = null) },
                onClick = { isMenuOpen = false; onClick() },
            )
            item(R.drawable.ic_edit, stringResource(R.string.ui_rename)) { dialog = OpenDialog.RENAME }
            item(
                if (isFavorite) R.drawable.ic_star_fill else R.drawable.ic_star,
                stringResource(if (isFavorite) R.string.ui_favorite_remove else R.string.ui_favorite_add),
            ) { onFavorite(!isFavorite) }
            item(R.drawable.ic_folder_move, stringResource(R.string.ui_folder_move)) { dialog = OpenDialog.MOVE }
            item(R.drawable.ic_upload, stringResource(R.string.ui_export), onExport)
            item(R.drawable.ic_delete, stringResource(R.string.ui_delete)) { dialog = OpenDialog.DELETE }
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
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.ui_folder_move)) },
        text = {
            Column(Modifier.selectableGroup().verticalScroll(rememberScrollState())) {
                FolderRow(stringResource(R.string.ui_folder_none), selected == null) { onSelect(null) }
                folders.forEach { FolderRow(it.name, selected == it.id) { onSelect(it.id) } }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text(stringResource(R.string.ui_cancel)) } },
    )
}

@Composable
private fun FolderRow(name: String, isSelected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(isSelected, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 52.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(isSelected, onClick = null)
        Text(name, Modifier.weight(1f).heightIn(min = 24.dp), style = MaterialTheme.typography.bodyLarge)
    }
}
