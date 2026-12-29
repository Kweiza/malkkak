package app.malgyeol.feature.transcript.dictionary

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.malgyeol.core.common.clockText
import app.malgyeol.core.database.model.TextChange
import app.malgyeol.core.ui.BackButton
import app.malgyeol.core.ui.Note
import app.malgyeol.core.ui.ScreenPadding
import app.malgyeol.core.ui.panel
import app.malgyeol.core.ui.panelSliceShape
import app.malgyeol.core.ui.tabular
import app.malgyeol.feature.transcript.R

/** 바꿀 자리를 앞뒤 말과 함께 보고 고른다. 다른 말의 앞부분일 수 있는 자리는 골라 두지 않는다. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TermReview(proposals: List<TermProposal>, onReplace: (List<TextChange>) -> Unit, onClose: () -> Unit) {
    var chosen by remember(proposals) { mutableStateOf(proposals.indices.filterTo(HashSet<Int>()) { proposals[it].match.isWholeWord } as Set<Int>) }
    BackHandler(onBack = onClose)
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.dictionary_review_title), style = MaterialTheme.typography.titleMedium) },
                navigationIcon = { BackButton(onClose) },
                actions = {
                    val isAll = chosen.size == proposals.size
                    TextButton({ chosen = if (isAll) emptySet() else proposals.indices.toSet() }) {
                        Text(stringResource(if (isAll) R.string.dictionary_choose_none else R.string.dictionary_choose_all))
                    }
                },
            )
        },
        bottomBar = {
            Button(
                { onReplace(chosen.map(proposals::get).toChanges()) },
                Modifier.fillMaxWidth().navigationBarsPadding().padding(ScreenPadding),
                enabled = chosen.isNotEmpty(),
            ) { Text(stringResource(R.string.dictionary_replace, chosen.size)) }
        },
    ) { insets ->
        LazyColumn(
            Modifier.fillMaxSize().padding(insets),
            contentPadding = PaddingValues(start = ScreenPadding, end = ScreenPadding, bottom = 16.dp),
        ) {
            item { Note(stringResource(R.string.dictionary_review_note)) }
            itemsIndexed(proposals) { i, proposal ->
                Surface(
                    Modifier.fillMaxWidth(),
                    shape = panelSliceShape(isFirst = i == 0, isLast = i == proposals.lastIndex),
                    color = MaterialTheme.colorScheme.panel,
                ) {
                    ProposalRow(proposal, i in chosen) { chosen = if (it) chosen + i else chosen - i }
                }
            }
        }
    }
}

@Composable
private fun ProposalRow(proposal: TermProposal, isChosen: Boolean, onChange: (Boolean) -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val text = remember(proposal, muted) {
        buildAnnotatedString {
            append(proposal.before)
            withStyle(SpanStyle(muted, textDecoration = TextDecoration.LineThrough)) { append(proposal.matched) }
            append(' ')
            withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(proposal.match.replacement) }
            append(proposal.after)
        }
    }
    Row(
        Modifier
            .toggleable(isChosen, role = Role.Checkbox, onValueChange = onChange)
            .heightIn(min = 64.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Checkbox(isChosen, onCheckedChange = null)
        Column(Modifier.weight(1f)) {
            Text(clockText(proposal.line.startMillis), style = MaterialTheme.typography.bodyMedium.tabular, color = muted)
            Text(text, style = MaterialTheme.typography.bodyLarge)
            if (!proposal.match.isWholeWord) {
                Text(stringResource(R.string.dictionary_maybe_other), style = MaterialTheme.typography.bodyMedium, color = muted)
            }
        }
    }
}
