package app.malgyeol.feature.transcript

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.malgyeol.core.database.model.LineChange
import app.malgyeol.core.ui.ActionRow
import app.malgyeol.core.ui.BottomSheet
import app.malgyeol.core.ui.SheetPadding
import app.malgyeol.core.ui.R as UiR

/** 한 칸에서 자주 쓰는 단어로 바꿔 적은 곳을 모두 늘어놓는다. 고르면 [WordSheet] 를 연다. */
@Composable
internal fun WordsSheet(row: TranscriptRow, onChoose: (LineChange) -> Unit, onDismiss: () -> Unit) {
    BottomSheet(stringResource(R.string.transcript_words), onDismiss) {
        for (word in row.words) {
            ActionRow(
                row.text.substring(word.start, word.end), { onChoose(word.change); onDismiss() },
                description = stringResource(R.string.transcript_word_heard, word.change.heard),
            )
        }
    }
}

/**
 * 자주 쓰는 단어로 바꿔 적은 곳 하나. 원래 들린 말을 보고 되돌린다.
 *
 * @param sameCount 이 녹음에서 같은 단어로 바꿔 적은 곳의 수.
 */
@Composable
internal fun WordSheet(
    row: TranscriptRow,
    word: RowWord,
    sameCount: Int,
    canEdit: Boolean,
    onPlay: () -> Unit,
    onRevert: (pick: (LineChange) -> Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val change = word.change
    BottomSheet(row.text.substring(word.start, word.end), onDismiss) {
        Column(Modifier.padding(horizontal = SheetPadding).padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.transcript_word_heard, change.heard), style = MaterialTheme.typography.bodyLarge)
            Text(
                stringResource(R.string.transcript_word_why, change.word),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        ActionRow(stringResource(R.string.transcript_play_from_here), { onPlay(); onDismiss() }, icon = UiR.drawable.ic_play)
        if (canEdit) {
            ActionRow(
                stringResource(R.string.transcript_word_revert), { onRevert { it.id == change.id }; onDismiss() },
                icon = UiR.drawable.ic_undo,
            )
            if (sameCount > 1) {
                ActionRow(
                    stringResource(R.string.transcript_word_revert_all, change.word, sameCount), { onRevert { it.word == change.word }; onDismiss() },
                    icon = UiR.drawable.ic_history,
                )
            }
        }
    }
}
