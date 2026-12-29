package app.malgyeol.feature.home

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.unit.dp
import app.malgyeol.core.database.model.Folder
import app.malgyeol.core.ui.BottomSheet
import app.malgyeol.core.ui.DestructiveDialog
import app.malgyeol.core.ui.DialogText
import app.malgyeol.core.ui.NameDialog
import app.malgyeol.core.ui.SheetPadding
import app.malgyeol.core.ui.TitleAndDescription
import app.malgyeol.core.ui.R as UiR

private enum class FolderDialog { CREATE, RENAME, DELETE }

@Composable
internal fun FolderSheet(
    folders: List<Folder>,
    onCreate: (String) -> Unit,
    onRename: (Long, String, (Boolean) -> Unit) -> Unit,
    onDelete: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    var dialog by rememberSaveable { mutableStateOf<FolderDialog?>(null) }
    var openedId by rememberSaveable { mutableStateOf<Long?>(null) }
    var isNameTaken by rememberSaveable { mutableStateOf(false) }
    val close = { dialog = null; isNameTaken = false }
    val open = { kind: FolderDialog, folder: Folder? -> openedId = folder?.id; dialog = kind }
    BottomSheet(
        stringResource(R.string.home_folder_manage),
        onDismiss,
        action = {
            TextButton({ open(FolderDialog.CREATE, null) }) {
                Icon(painterResource(UiR.drawable.ic_folder_add), contentDescription = null, Modifier.size(20.dp))
                Text(stringResource(UiR.string.ui_folder_new), Modifier.padding(start = 6.dp))
            }
        },
    ) {
        if (folders.isEmpty()) DialogText(stringResource(R.string.home_folder_empty))
        folders.forEach { folder ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = SheetPadding, end = 12.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TitleAndDescription(
                    folder.name,
                    stringResource(R.string.home_folder_count, folder.recordingCount),
                    Modifier.weight(1f),
                )
                FolderButton(UiR.drawable.ic_edit, stringResource(R.string.home_folder_rename_named, folder.name)) { open(FolderDialog.RENAME, folder) }
                FolderButton(UiR.drawable.ic_delete, stringResource(R.string.home_folder_delete_named, folder.name)) { open(FolderDialog.DELETE, folder) }
            }
        }
    }
    val opened = folders.find { it.id == openedId }
    when (dialog) {
        FolderDialog.CREATE -> NameDialog(
            title = stringResource(UiR.string.ui_folder_new),
            initial = "",
            onSave = { onCreate(it); close() },
            onDismiss = close,
        )
        FolderDialog.RENAME -> if (opened != null) NameDialog(
            title = stringResource(R.string.home_folder_rename),
            initial = opened.name,
            onSave = { name -> onRename(opened.id, name) { isDone -> if (isDone) close() else isNameTaken = true } },
            onDismiss = close,
            error = if (isNameTaken) stringResource(R.string.home_folder_name_taken) else null,
        )
        FolderDialog.DELETE -> if (opened != null) DestructiveDialog(
            title = stringResource(R.string.home_folder_delete_title),
            body = stringResource(R.string.home_folder_delete_body, opened.name),
            action = stringResource(UiR.string.ui_delete),
            onConfirm = { onDelete(opened.id) },
            onDismiss = close,
        )
        null -> Unit
    }
}

@Composable
private fun FolderButton(@DrawableRes icon: Int, description: String, onClick: () -> Unit) {
    IconButton(onClick) {
        Icon(painterResource(icon), description, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
