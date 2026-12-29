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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import app.malgyeol.core.ui.durationText
import app.malgyeol.core.ui.speaker

private sealed interface SpeakerTask {
    data class Actions(val speaker: Speaker) : SpeakerTask
    data class Rename(val speaker: Speaker) : SpeakerTask
    data class Merge(val speaker: Speaker) : SpeakerTask
}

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
    var task by remember { mutableStateOf<SpeakerTask?>(null) }
    when (val open = task) {
        null -> BottomSheet(stringResource(R.string.transcript_speakers), onDismiss) {
            val total = page.shares.sumOf { it.talkMillis }
            for (share in page.shares) {
                ShareRow(share, total, onClick = share.speaker?.let { { task = SpeakerTask.Actions(it) } })
            }
            Text(
                stringResource(R.string.transcript_share_note),
                Modifier.padding(horizontal = SheetPadding, vertical = 8.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        is SpeakerTask.Actions -> BottomSheet(open.speaker.label(), onDismiss = { task = null }) {
            ActionRow(stringResource(R.string.transcript_speaker_rename), { task = SpeakerTask.Rename(open.speaker) })
            if (page.transcript.speakers.size > 1) {
                ActionRow(
                    stringResource(R.string.transcript_speaker_merge), { task = SpeakerTask.Merge(open.speaker) },
                    stringResource(R.string.transcript_speaker_merge_body),
                )
            }
            ActionRow(
                stringResource(R.string.transcript_speaker_split), { onSplit(open.speaker); onDismiss() },
                stringResource(R.string.transcript_speaker_split_body),
            )
            for (merged in page.transcript.merged[open.speaker.id].orEmpty()) {
                ActionRow(stringResource(R.string.transcript_speaker_unmerge, merged.label()), { onUnmerge(merged.id); onDismiss() })
            }
        }
        is SpeakerTask.Rename -> NameDialog(
            title = stringResource(R.string.transcript_speaker_rename),
            initial = open.speaker.name.orEmpty(),
            onSave = { onRename(open.speaker.id, it); task = null },
            onDismiss = { task = null },
        )
        is SpeakerTask.Merge -> BottomSheet(stringResource(R.string.transcript_speaker_merge_into, open.speaker.label()), { task = null }) {
            for (other in page.transcript.speakers.filter { it != open.speaker }) {
                SpeakerRow(other) { onMerge(open.speaker.id, other.id); onDismiss() }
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
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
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
            .clickable(role = Role.Button, onClick = onClick)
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
