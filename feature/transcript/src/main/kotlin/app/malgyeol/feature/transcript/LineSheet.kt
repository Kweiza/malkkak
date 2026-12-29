package app.malgyeol.feature.transcript

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.malgyeol.core.common.clockText
import app.malgyeol.core.database.model.TranscriptLine
import app.malgyeol.core.ui.ActionRow
import app.malgyeol.core.ui.BottomSheet
import app.malgyeol.core.ui.SheetPadding

/** 줄 하나에 할 수 있는 일. */
internal enum class LineTask { EDIT, SPEAKER, SELECT, REPEAT, BOOKMARK, COPY, RESTORE, HISTORY }

@Composable
internal fun LineSheet(line: TranscriptLine, canEdit: Boolean, onChoose: (LineTask) -> Unit, onDismiss: () -> Unit) {
    val title = listOfNotNull(line.speaker.label(), clockText(line.startMillis)).joinToString(" · ")
    BottomSheet(title, onDismiss) {
        @Composable
        fun task(task: LineTask, @StringRes text: Int) = ActionRow(stringResource(text), { onChoose(task); onDismiss() })

        if (canEdit && line.isTextEdited) {
            Text(
                stringResource(R.string.transcript_original_is, line.originalText.ifEmpty { stringResource(R.string.transcript_original_none) }),
                Modifier.padding(horizontal = SheetPadding).padding(bottom = 8.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (canEdit) {
            task(LineTask.EDIT, if (line.isFailed) R.string.transcript_write else R.string.transcript_edit)
            task(LineTask.SPEAKER, R.string.transcript_speaker_change)
        }
        task(LineTask.REPEAT, R.string.transcript_repeat_line)
        task(LineTask.BOOKMARK, R.string.transcript_bookmark_here)
        if (line.text.isNotEmpty()) task(LineTask.COPY, R.string.transcript_copy)
        if (canEdit) {
            task(LineTask.SELECT, R.string.transcript_select_lines)
            if (line.isTextEdited) task(LineTask.RESTORE, R.string.transcript_restore_line)
            task(LineTask.HISTORY, R.string.transcript_line_history)
        }
    }
}
