package app.malgyeol.feature.transcript

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import app.malgyeol.core.database.model.Speaker
import app.malgyeol.core.database.model.SpeakerPick
import app.malgyeol.core.ui.ActionRow
import app.malgyeol.core.ui.BottomSheet
import app.malgyeol.core.ui.NameDialog
import app.malgyeol.core.ui.SheetPadding
import app.malgyeol.core.ui.TitleAndDescription
import app.malgyeol.core.ui.afterSheet
import app.malgyeol.core.ui.durationText
import app.malgyeol.core.ui.speaker
import app.malgyeol.core.ui.R as UiR

/** 화자 하나를 골라 들어간 자리. */
private enum class SpeakerTask { ACTIONS, RENAME, MERGE }

/** 화자마다 얼마나 말했는지 보고, 이름을 붙이고, 합치고, 나눈다. */
@Composable
internal fun SpeakersSheet(
    page: TranscriptPage,
    onRename: (Long, String) -> Unit,
    onMerge: (from: Long, into: Long) -> Unit,
    onUnmerge: (Long) -> Unit,
    onSplit: (Speaker) -> Unit,
    onDismiss: () -> Unit,
) {
    var chosenId by rememberSaveable { mutableStateOf<Long?>(null) }
    var task by rememberSaveable { mutableStateOf(SpeakerTask.ACTIONS) }
    val back = { chosenId = null; task = SpeakerTask.ACTIONS }
    val chosen = page.transcript.speakers.find { it.id == chosenId }
    if (chosen == null) {
        BottomSheet(stringResource(R.string.transcript_speakers), onDismiss) {
            val total = page.shares.sumOf { it.talkMillis }
            for (share in page.shares) {
                ShareRow(share, total, onClick = share.speaker?.let { { chosenId = it.id } })
            }
            Text(
                stringResource(R.string.transcript_share_note),
                Modifier.padding(horizontal = SheetPadding, vertical = 8.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }
    when (task) {
        SpeakerTask.ACTIONS -> BottomSheet(chosen.label(), onDismiss = back) {
            ActionRow(stringResource(R.string.transcript_speaker_rename), { task = SpeakerTask.RENAME })
            if (page.transcript.speakers.size > 1) {
                ActionRow(
                    stringResource(R.string.transcript_speaker_merge), { task = SpeakerTask.MERGE },
                    stringResource(R.string.transcript_speaker_merge_body),
                )
            }
            ActionRow(
                stringResource(R.string.transcript_speaker_split), { onSplit(chosen); onDismiss() },
                stringResource(R.string.transcript_speaker_split_body),
            )
            for (merged in page.transcript.merged[chosen.id].orEmpty()) {
                ActionRow(stringResource(R.string.transcript_speaker_unmerge, merged.label()), { onUnmerge(merged.id); onDismiss() })
            }
        }
        SpeakerTask.RENAME -> NameDialog(
            title = stringResource(R.string.transcript_speaker_rename),
            initial = chosen.name.orEmpty(),
            onSave = { onRename(chosen.id, it); back() },
            onDismiss = back,
        )
        SpeakerTask.MERGE -> BottomSheet(stringResource(R.string.transcript_speaker_merge_into, chosen.label()), back) {
            for (other in page.transcript.speakers.filter { it != chosen }) {
                SpeakerRow(other) { onMerge(chosen.id, other.id); onDismiss() }
            }
        }
    }
}

@Composable
private fun ShareRow(share: SpeakerShare, totalMillis: Long, onClick: (() -> Unit)?) {
    val percent = if (totalMillis > 0) (share.talkMillis * 100 / totalMillis).toInt() else 0
    val facts = listOfNotNull(
        stringResource(R.string.transcript_share, durationText(share.talkMillis), percent, share.lineCount),
        if (share.likelyMillis > 0) stringResource(R.string.transcript_share_likely, durationText(share.likelyMillis)) else null,
    )
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = afterSheet(act = onClick)) else Modifier)
            .heightIn(min = 64.dp)
            .padding(horizontal = SheetPadding, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        SpeakerDot(share.speaker)
        TitleAndDescription(
            share.speaker?.label() ?: stringResource(R.string.transcript_speaker_unknown),
            facts.joinToString("\n"),
            Modifier.weight(1f),
        )
        // 이름을 바꾸고 합치는 길이 이 줄 뒤에 있다.
        if (onClick != null) Icon(painterResource(UiR.drawable.ic_more), null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** 줄에 붙일 화자를 고른다. */
@Composable
internal fun SpeakerPickSheet(
    title: String,
    speakers: List<Speaker>,
    canRestore: Boolean,
    onPick: (SpeakerPick) -> Unit,
    onDismiss: () -> Unit,
) {
    val pick = { it: SpeakerPick -> onPick(it); onDismiss() }
    BottomSheet(title, onDismiss) {
        for (speaker in speakers) SpeakerRow(speaker) { pick(SpeakerPick.Existing(speaker.id)) }
        ActionRow(
            stringResource(R.string.transcript_speaker_new), { pick(SpeakerPick.New) },
            stringResource(R.string.transcript_speaker_new_body),
        )
        ActionRow(stringResource(R.string.transcript_speaker_unknown), { pick(SpeakerPick.Unknown) })
        if (canRestore) ActionRow(stringResource(R.string.transcript_speaker_by_model), { pick(SpeakerPick.ByModel) })
    }
}

@Composable
private fun SpeakerRow(speaker: Speaker, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = afterSheet(act = onClick))
            .heightIn(min = 56.dp)
            .padding(horizontal = SheetPadding, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        SpeakerDot(speaker)
        Text(speaker.label(), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
    }
}

/** 화자의 색. 모르는 화자는 빈 회색이다. */
@Composable
private fun SpeakerDot(speaker: Speaker?) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.size(12.dp).background(speaker?.let { colors.speaker(it.number) } ?: colors.outlineVariant, CircleShape))
}
