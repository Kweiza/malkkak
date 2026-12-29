package app.malgyeol.feature.transcript

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.malgyeol.core.common.clockText
import app.malgyeol.core.common.text.diffWords
import app.malgyeol.core.common.text.toWords
import app.malgyeol.core.database.model.EditChange
import app.malgyeol.core.database.model.TextChange
import app.malgyeol.core.database.model.TranscriptEdit
import app.malgyeol.core.ui.BackButton
import app.malgyeol.core.ui.Note
import app.malgyeol.core.ui.Panel
import app.malgyeol.core.ui.ScreenPadding
import app.malgyeol.core.ui.currentLocale
import app.malgyeol.core.ui.timeText
import app.malgyeol.core.ui.toLocalDateTime

/** 고친 기록. 사람이 고친 것과 용어 사전이 바꾼 것을 모두 보여 준다. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HistoryScreen(edits: List<TranscriptEdit>, snackbar: SnackbarHostState, onUndo: (Long) -> Unit, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.transcript_history), style = MaterialTheme.typography.titleMedium) },
                navigationIcon = { BackButton(onClose) },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { insets ->
        LazyColumn(
            Modifier.fillMaxSize().padding(insets),
            contentPadding = PaddingValues(start = ScreenPadding, end = ScreenPadding, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item { Note(stringResource(if (edits.isEmpty()) R.string.transcript_history_empty else R.string.transcript_history_note)) }
            items(edits, key = { it.id }) { EditCard(it, onUndo = { onUndo(it.id) }) }
        }
    }
}

@Composable
private fun EditCard(edit: TranscriptEdit, onUndo: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Panel {
        Row(Modifier.padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(edit.change.title(), style = MaterialTheme.typography.titleMedium)
                Text(
                    edit.createdAt.toLocalDateTime().timeText(currentLocale()),
                    style = MaterialTheme.typography.bodyMedium, color = muted,
                )
                when (val change = edit.change) {
                    is EditChange.Text -> ChangedWords(change.change)
                    is EditChange.Terms -> ChangedLines(change.changes)
                    else -> Unit
                }
            }
            if (edit.isUndone) {
                Text(stringResource(R.string.transcript_undone), Modifier.padding(end = 12.dp), style = MaterialTheme.typography.bodyMedium, color = muted)
            } else {
                TextButton(onUndo) { Text(stringResource(R.string.transcript_undo)) }
            }
        }
    }
}

@Composable
private fun EditChange.title(): String = when (this) {
    is EditChange.Text -> stringResource(R.string.transcript_history_text, clockText(change.line.startMillis))
    is EditChange.Terms -> stringResource(R.string.transcript_history_terms, changes.size)
    is EditChange.Speakers -> {
        val speaker = to?.label() ?: stringResource(R.string.transcript_speaker_unknown)
        lines.singleOrNull()?.let { stringResource(R.string.transcript_history_speaker, clockText(it.startMillis), speaker) }
            ?: stringResource(R.string.transcript_history_speakers, lines.size, speaker)
    }
    is EditChange.Split -> stringResource(R.string.transcript_history_split, clockText(line.startMillis))
    is EditChange.Rename -> {
        val numbered = stringResource(R.string.transcript_speaker, speaker.number)
        stringResource(R.string.transcript_history_rename, from ?: numbered, to ?: numbered)
    }
    is EditChange.Merge -> stringResource(R.string.transcript_history_merge, from.label(), into.label())
    is EditChange.Unmerge -> stringResource(R.string.transcript_history_unmerge, speaker.label())
}

/** 처음에는 몇 줄만 보여 준다. 한 번에 수백 줄을 바꿀 수도 있다. */
@Composable
private fun ChangedLines(changes: List<TextChange>) {
    var isOpen by rememberSaveable { mutableStateOf(false) }
    for (change in if (isOpen) changes else changes.take(FEW)) ChangedWords(change)
    if (changes.size > FEW && !isOpen) {
        TextButton({ isOpen = true }) { Text(stringResource(R.string.transcript_show_all, changes.size)) }
    }
}

private const val FEW = 3

@Composable
private fun ChangedWords(change: TextChange) {
    val none = stringResource(R.string.transcript_nothing)
    val text = remember(change, none) { change.changedWords(none) }
    Text(text, style = MaterialTheme.typography.bodyMedium)
}

/** 바뀐 낱말만 「앞 → 뒤」로 적는다. 글 전체를 두 번 보여 주면 무엇이 달라졌는지 찾아야 한다. */
private fun TextChange.changedWords(none: String): AnnotatedString {
    val old = before.toWords()
    val new = after.toWords()
    val blocks = diffWords(old, new).filterNot { it.isSame }
    return buildAnnotatedString {
        blocks.forEachIndexed { i, block ->
            if (i > 0) append('\n')
            append(old.subList(block.beforeStart, block.beforeEnd).joinToString(" ").ifEmpty { none })
            append(" → ")
            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) {
                append(new.subList(block.afterStart, block.afterEnd).joinToString(" ").ifEmpty { none })
            }
        }
    }
}
