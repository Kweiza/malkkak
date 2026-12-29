package app.malgyeol.feature.transcript

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import app.malgyeol.core.common.clockText
import app.malgyeol.core.common.text.tidy
import app.malgyeol.core.database.model.LineSplit
import app.malgyeol.core.database.model.TranscriptLine
import app.malgyeol.core.database.model.splitAt
import app.malgyeol.core.ui.AppTextField
import app.malgyeol.core.ui.DestructiveDialog
import app.malgyeol.core.ui.Note
import app.malgyeol.core.ui.PanelPadding
import app.malgyeol.core.ui.ScreenPadding
import app.malgyeol.core.ui.ScrolledUnder
import app.malgyeol.core.ui.SectionTitle
import app.malgyeol.core.ui.rememberSaving
import app.malgyeol.core.ui.R as UiR

/**
 * 줄 하나를 들으면서 고치는 화면.
 *
 * @param onSave 적었으면 true. [onSplit] 도 같다. 그때만 닫는다.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LineEditor(
    line: TranscriptLine,
    isRepeating: Boolean,
    onListen: (Boolean) -> Unit,
    onSave: suspend (String) -> Boolean,
    onSplit: suspend (LineSplit) -> Boolean,
    onClose: () -> Unit,
) {
    var value by rememberSaveable(line.id, stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(line.text, TextRange(line.text.length)))
    }
    var isLeaving by rememberSaveable { mutableStateOf(false) }
    val isChanged = value.text.tidy() != line.text
    val saving = rememberSaving()
    val close = { if (isChanged) isLeaving = true else onClose() }
    BackHandler(onBack = close)
    val scroll = rememberScrollState()
    Scaffold(
        topBar = {
            ScrolledUnder(scroll.canScrollBackward) {
                TopAppBar(
                    title = { Text(stringResource(if (line.isFailed) R.string.transcript_write else R.string.transcript_edit)) },
                    navigationIcon = { IconButton(close) { Icon(painterResource(UiR.drawable.ic_close), stringResource(R.string.transcript_close)) } },
                    actions = { TextButton({ saving.start(onClose) { onSave(value.text) } }, enabled = isChanged) { Text(stringResource(UiR.string.ui_save)) } },
                )
            }
        },
    ) { insets ->
        Column(
            Modifier
                .padding(insets)
                .consumeWindowInsets(insets)
                .imePadding()
                .verticalScroll(scroll)
                .padding(horizontal = ScreenPadding)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AppTextField(
                value = value,
                onValueChange = { value = it },
                modifier = Modifier.fillMaxWidth(),
                label = listOfNotNull(line.speaker.label(), clockText(line.startMillis)).joinToString(" · "),
                minLines = 3,
                isLocked = saving.isLocked,
            )
            FilledTonalButton({ onListen(!isRepeating) }, Modifier.fillMaxWidth()) {
                Text(stringResource(if (isRepeating) R.string.transcript_listen_stop else R.string.transcript_repeat_line))
            }
            if (line.words.size > 1) {
                val split = remember(line, value) { line.splitAt(value.text, value.selection.end) }
                FilledTonalButton({ split?.let { saving.start(onClose) { onSplit(it) } } }, Modifier.fillMaxWidth(), enabled = split != null) {
                    Text(stringResource(R.string.transcript_split_here))
                }
                Text(
                    if (split == null) stringResource(R.string.transcript_split_how)
                    else stringResource(R.string.transcript_split_preview, split.firstText.takeLast(PREVIEW), split.secondText.take(PREVIEW)),
                    Modifier.padding(horizontal = PanelPadding),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (line.originalText.isNotEmpty() && value.text.tidy() != line.originalText) {
                SectionTitle(stringResource(R.string.transcript_original))
                Text(line.originalText, Modifier.padding(horizontal = PanelPadding), style = MaterialTheme.typography.bodyLarge)
                TextButton({ value = TextFieldValue(line.originalText, TextRange(line.originalText.length)) }, enabled = !saving.isLocked) {
                    Text(stringResource(R.string.transcript_restore_line))
                }
            }
            Note(stringResource(R.string.transcript_edit_note))
        }
    }
    if (isLeaving) {
        DestructiveDialog(
            title = stringResource(R.string.transcript_discard_title),
            body = stringResource(R.string.transcript_discard_body),
            action = stringResource(R.string.transcript_discard),
            onConfirm = onClose,
            onDismiss = { isLeaving = false },
        )
    }
}

private const val PREVIEW = 12
