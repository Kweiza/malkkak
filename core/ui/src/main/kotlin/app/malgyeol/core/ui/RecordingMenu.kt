package app.malgyeol.core.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource

data class FolderChoice(val id: Long, val name: String)

private enum class OpenDialog { RENAME, MOVE }

/**
 * 녹음 하나의 「더 보기」 단추와 거기서 열리는 대화상자. 목록과 재생 화면이 함께 쓴다.
 *
 * @param onDelete 휴지통으로 옮긴다. 되돌릴 수 있는 일이라 묻지 않고 빨강도 아니다.
 */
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
    var dialog by rememberSaveable { mutableStateOf<OpenDialog?>(null) }
    val close = { dialog = null }

    MoreMenu(
        title,
        listOf(
            MenuAction(R.drawable.ic_edit, stringResource(R.string.ui_rename)) { dialog = OpenDialog.RENAME },
            MenuAction(
                if (isFavorite) R.drawable.ic_star_fill else R.drawable.ic_star,
                stringResource(if (isFavorite) R.string.ui_favorite_remove else R.string.ui_favorite_add),
            ) { onFavorite(!isFavorite) },
            MenuAction(R.drawable.ic_folder_move, stringResource(R.string.ui_folder_move)) { dialog = OpenDialog.MOVE },
            MenuAction(R.drawable.ic_upload, stringResource(R.string.ui_export), onExport),
            MenuAction(R.drawable.ic_delete, stringResource(R.string.ui_delete), onDelete),
        ),
        modifier,
    )

    when (dialog) {
        OpenDialog.RENAME -> NameDialog(
            title = stringResource(R.string.ui_rename),
            initial = title,
            onSave = { onRename(it); close() },
            onDismiss = close,
        )
        OpenDialog.MOVE -> FolderDialog(folderId, folders, onSelect = { onMove(it); close() }, onDismiss = close)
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
