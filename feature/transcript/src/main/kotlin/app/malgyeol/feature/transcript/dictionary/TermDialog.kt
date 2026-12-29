package app.malgyeol.feature.transcript.dictionary

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.malgyeol.core.database.model.Folder
import app.malgyeol.core.database.model.Term
import app.malgyeol.core.database.model.TermRefusal
import app.malgyeol.core.database.model.toTermText
import app.malgyeol.core.ui.AppDialog
import app.malgyeol.core.ui.AppMenu
import app.malgyeol.core.ui.AppTextField
import app.malgyeol.core.ui.DestructiveDialog
import app.malgyeol.core.ui.DialogAction
import app.malgyeol.core.ui.MenuItem
import app.malgyeol.core.ui.SheetPadding
import app.malgyeol.core.ui.cancelAction
import app.malgyeol.core.ui.rememberSaving
import app.malgyeol.feature.transcript.R
import app.malgyeol.core.ui.R as UiR

/**
 * 단어 하나를 넣거나 고친다.
 *
 * @param onSave 적었으면 true. 그때만 닫는다. 받지 않는 단어이면 `onRefused` 로 그 까닭을 준다.
 * @param onDelete null 이면 새 단어다.
 */
@Composable
internal fun TermDialog(
    term: Term,
    folders: List<Folder>,
    currentFolderId: Long?,
    onSave: suspend (Term, onRefused: (TermRefusal) -> Unit) -> Boolean,
    onDelete: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    var text by rememberSaveable { mutableStateOf(term.text) }
    var heard by rememberSaveable { mutableStateOf(term.heard.joinToString("\n")) }
    var folderId by rememberSaveable { mutableStateOf(term.folderId) }
    var isDeleting by rememberSaveable { mutableStateOf(false) }
    var refusal by remember(text, heard) { mutableStateOf<TermRefusal?>(null) }
    val resources = LocalResources.current
    val saving = rememberSaving()
    if (isDeleting && onDelete != null) {
        DestructiveDialog(
            stringResource(R.string.dictionary_delete_title), stringResource(R.string.dictionary_delete_body, term.text),
            stringResource(UiR.string.ui_delete), onConfirm = { onDelete(); onDismiss() }, onDismiss = { isDeleting = false },
        )
        return
    }
    val heardList = heard.lines().filter(String::isNotBlank)
    AppDialog(
        stringResource(if (onDelete == null) R.string.dictionary_add else R.string.dictionary_edit), onDismiss,
        confirm = DialogAction(stringResource(UiR.string.ui_save), text.isNotBlank()) {
            saving.start(onDismiss) { onSave(Term(term.id, text, heardList, folderId)) { refusal = it } }
        },
        dismiss = cancelAction(onDismiss),
    ) {
        Column(Modifier.padding(horizontal = SheetPadding), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // 발음이 모자란 것과 넘치는 것은 발음 칸에, 나머지는 단어 칸에 알린다.
            val isAboutHeard = refusal?.let { it.reason == TermRefusal.Reason.TOO_MANY_READINGS || it.text != text.toTermText() }
            AppTextField(
                text, { text = it }, Modifier.fillMaxWidth(),
                label = stringResource(R.string.dictionary_term),
                error = refusal?.takeIf { isAboutHeard == false }?.let { resources.whyRefused(it.reason) },
                singleLine = true,
                isLocked = saving.isLocked,
            )
            AppTextField(
                heard, { heard = it }, Modifier.fillMaxWidth(),
                label = stringResource(R.string.dictionary_heard),
                help = when {
                    heardList.isNotEmpty() && text.isNotBlank() -> stringResource(R.string.dictionary_heard_effect, heardList.first().trim(), text.trim())
                    text.needsReading() -> stringResource(R.string.dictionary_heard_wanted)
                    else -> stringResource(R.string.dictionary_heard_help)
                },
                error = refusal?.takeIf { isAboutHeard == true }?.let {
                    if (it.reason == TermRefusal.Reason.TOO_MANY_READINGS) resources.whyRefused(it.reason) else resources.refusalText(it)
                },
                minLines = 2,
                isLocked = saving.isLocked,
            )
            if (folders.isNotEmpty()) FolderPicker(folderId, folders, currentFolderId, isLocked = saving.isLocked) { folderId = it }
            if (onDelete != null) {
                TextButton(
                    { isDeleting = true },
                    Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text(stringResource(UiR.string.ui_delete)) }
            }
        }
    }
}

/** 지금 녹음의 폴더를 맨 앞에 둔다. */
@Composable
private fun FolderPicker(chosen: Long?, folders: List<Folder>, currentFolderId: Long?, isLocked: Boolean, onChoose: (Long?) -> Unit) {
    var isOpen by remember { mutableStateOf(false) }
    val everywhere = stringResource(R.string.dictionary_everywhere)
    Box {
        FilledTonalButton({ isOpen = true }, Modifier.fillMaxWidth(), enabled = !isLocked) {
            Text(folders.find { it.id == chosen }?.let { stringResource(R.string.dictionary_only_in, it.name) } ?: everywhere)
        }
        AppMenu(isOpen, { isOpen = false }) {
            MenuItem(everywhere, { isOpen = false; onChoose(null) }, isChosen = chosen == null)
            for (folder in folders.sortedByDescending { it.id == currentFolderId }) {
                MenuItem(
                    stringResource(R.string.dictionary_only_in, folder.name), { isOpen = false; onChoose(folder.id) },
                    isChosen = chosen == folder.id,
                )
            }
        }
    }
}
