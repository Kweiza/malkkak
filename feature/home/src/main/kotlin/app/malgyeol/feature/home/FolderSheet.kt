package app.malgyeol.feature.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.malgyeol.core.database.model.Folder
import app.malgyeol.core.ui.DestructiveDialog
import app.malgyeol.core.ui.NameDialog
import app.malgyeol.core.ui.TitleAndDescription
import app.malgyeol.core.ui.R as UiR

private sealed interface FolderDialog {
    data object Create : FolderDialog
    data class Rename(val folder: Folder, val isNameTaken: Boolean = false) : FolderDialog
    data class Delete(val folder: Folder) : FolderDialog
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FolderSheet(
    folders: List<Folder>,
    onCreate: (String) -> Unit,
    onRename: (Long, String, (Boolean) -> Unit) -> Unit,
    onDelete: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    var dialog by remember { mutableStateOf<FolderDialog?>(null) }
    val close = { dialog = null }
    ModalBottomSheet(onDismiss) {
        Column(Modifier.padding(bottom = 20.dp).verticalScroll(rememberScrollState())) {
            Row(
                Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(stringResource(R.string.home_folder_manage), style = MaterialTheme.typography.titleMedium)
                TextButton({ dialog = FolderDialog.Create }) {
                    Icon(painterResource(UiR.drawable.ic_folder_add), contentDescription = null)
                    Text(stringResource(UiR.string.ui_folder_new), Modifier.padding(start = 6.dp))
                }
            }
            if (folders.isEmpty()) {
                Text(
                    stringResource(R.string.home_folder_empty),
                    Modifier.padding(24.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            folders.forEach { folder ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = 24.dp, end = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TitleAndDescription(
                        folder.name,
                        stringResource(R.string.home_folder_count, folder.recordingCount),
                        Modifier.weight(1f),
                    )
                    IconButton({ dialog = FolderDialog.Rename(folder) }) {
                        Icon(painterResource(UiR.drawable.ic_edit), stringResource(R.string.home_folder_rename))
                    }
                    IconButton({ dialog = FolderDialog.Delete(folder) }) {
                        Icon(painterResource(UiR.drawable.ic_delete), stringResource(UiR.string.ui_delete))
                    }
                }
            }
        }
    }
    when (val open = dialog) {
        FolderDialog.Create -> NameDialog(
            title = stringResource(UiR.string.ui_folder_new),
            initial = "",
            onSave = { onCreate(it); close() },
            onDismiss = close,
        )
        is FolderDialog.Rename -> NameDialog(
            title = stringResource(R.string.home_folder_rename),
            initial = open.folder.name,
            onSave = { name ->
                onRename(open.folder.id, name) { isDone ->
                    if (isDone) close() else dialog = open.copy(isNameTaken = true)
                }
            },
            onDismiss = close,
            error = if (open.isNameTaken) stringResource(R.string.home_folder_name_taken) else null,
        )
        is FolderDialog.Delete -> DestructiveDialog(
            title = stringResource(R.string.home_folder_delete_title),
            body = stringResource(R.string.home_folder_delete_body, open.folder.name),
            action = stringResource(UiR.string.ui_delete),
            onConfirm = { onDelete(open.folder.id) },
            onDismiss = close,
        )
        null -> Unit
    }
}
