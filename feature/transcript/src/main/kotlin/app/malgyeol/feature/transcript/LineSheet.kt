package app.malgyeol.feature.transcript

import androidx.annotation.DrawableRes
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
import app.malgyeol.core.ui.R as UiR

/** 줄 하나에 할 수 있는 일. */
internal enum class LineTask { EDIT, SPEAKER, SELECT, REPEAT, BOOKMARK, COPY, RESTORE, HISTORY }

@Composable
internal fun LineSheet(line: TranscriptLine, canEdit: Boolean, onChoose: (LineTask) -> Unit, onDismiss: () -> Unit) {
    val title = listOfNotNull(line.speaker.label(), clockText(line.startMillis)).joinToString(" · ")
    BottomSheet(title, onDismiss) {
        @Composable
        fun task(task: LineTask, @StringRes text: Int, @DrawableRes icon: Int) =
            ActionRow(stringResource(text), { onChoose(task); onDismiss() }, icon = icon)

        if (canEdit && line.isTextEdited) {
            Text(
                stringResource(R.string.transcript_original_is, line.originalText.ifEmpty { stringResource(R.string.transcript_original_none) }),
                Modifier.padding(horizontal = SheetPadding).padding(bottom = 8.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (canEdit) {
            task(LineTask.EDIT, if (line.isFailed) R.string.transcript_write else R.string.transcript_edit, UiR.drawable.ic_edit)
            task(LineTask.SPEAKER, R.string.transcript_speaker_change, UiR.drawable.ic_person)
        }
        task(LineTask.REPEAT, R.string.transcript_repeat_line, UiR.drawable.ic_repeat)
        task(LineTask.BOOKMARK, R.string.transcript_bookmark_here, UiR.drawable.ic_bookmark_add)
        if (line.text.isNotEmpty()) task(LineTask.COPY, R.string.transcript_copy, UiR.drawable.ic_copy)
        if (canEdit) {
            task(LineTask.SELECT, R.string.transcript_select_lines, UiR.drawable.ic_select)
            if (line.isTextEdited) task(LineTask.RESTORE, R.string.transcript_restore_line, UiR.drawable.ic_undo)
            task(LineTask.HISTORY, R.string.transcript_line_history, UiR.drawable.ic_history)
        }
    }
}
