package app.malgyeol.feature.transcript

import androidx.activity.compose.BackHandler
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import app.malgyeol.core.ui.BackButton
import app.malgyeol.core.ui.BarSearchField
import app.malgyeol.core.ui.tabular
import app.malgyeol.core.ui.R as UiR

/** 글에서 찾는 동안의 위쪽 막대. [chosen] 은 지금 보는 자리가 몇 번째인가(0 부터). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SearchBar(query: String, count: Int, chosen: Int, onQuery: (String) -> Unit, onMove: (Int) -> Unit, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    val place = stringResource(if (count == 0) R.string.transcript_search_none else R.string.transcript_search_place, chosen + 1, count)
    TopAppBar(
        title = {
            BarSearchField(
                query, onQuery, stringResource(R.string.transcript_search),
                onSearch = { onMove(1) },
                suffix = {
                    if (query.isNotBlank()) {
                        Text(
                            if (count == 0) "0" else "${chosen + 1}/$count",
                            Modifier.semantics { contentDescription = place; liveRegion = LiveRegionMode.Polite },
                            style = MaterialTheme.typography.bodyMedium.tabular,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
            )
        },
        navigationIcon = { BackButton(onClose, stringResource(R.string.transcript_search_close)) },
        actions = {
            IconButton({ onMove(-1) }, enabled = count > 0) {
                Icon(painterResource(UiR.drawable.ic_expand_more), stringResource(R.string.transcript_search_previous), Modifier.rotate(180f))
            }
            IconButton({ onMove(1) }, enabled = count > 0) {
                Icon(painterResource(UiR.drawable.ic_expand_more), stringResource(R.string.transcript_search_next))
            }
        },
    )
}

/** 여러 줄을 고르는 동안의 위쪽 막대. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SelectionBar(count: Int, onChangeSpeaker: () -> Unit, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    TopAppBar(
        title = {
            Text(
                if (count == 0) stringResource(R.string.transcript_select_none) else stringResource(R.string.transcript_selected, count),
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        },
        navigationIcon = {
            IconButton(onClose) { Icon(painterResource(UiR.drawable.ic_close), stringResource(R.string.transcript_select_close)) }
        },
        actions = { TextButton(onChangeSpeaker, enabled = count > 0) { Text(stringResource(R.string.transcript_speaker_change)) } },
    )
}
