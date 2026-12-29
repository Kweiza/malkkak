package app.malgyeol.feature.home

import androidx.annotation.DrawableRes
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.malgyeol.core.database.model.Folder
import app.malgyeol.core.database.model.RecordingSort
import app.malgyeol.core.ui.AppMenu
import app.malgyeol.core.ui.MenuItem
import app.malgyeol.core.ui.ScreenPadding
import app.malgyeol.core.ui.panel
import app.malgyeol.core.ui.R as UiR

/** 왼쪽은 무엇을 볼지, 오른쪽 끝은 목록 전체에 거는 단추. 폴더가 많아 칩이 옆으로 밀려도 단추는 제자리에 있다. */
@Composable
internal fun ListTools(
    selected: HomeFilter,
    folders: List<Folder>,
    sort: RecordingSort,
    onSelect: (HomeFilter) -> Unit,
    onSort: (RecordingSort) -> Unit,
    onManage: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).horizontalScroll(rememberScrollState()).padding(start = ScreenPadding, end = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChoice(selected == HomeFilter.All, stringResource(R.string.home_filter_all)) { onSelect(HomeFilter.All) }
            FilterChoice(selected == HomeFilter.Favorites, stringResource(R.string.home_filter_favorites)) { onSelect(HomeFilter.Favorites) }
            for (folder in folders) {
                val filter = HomeFilter.InFolder(folder.id)
                FilterChoice(selected == filter, folder.name) { onSelect(filter) }
            }
        }
        SortButton(sort, onSort)
        ToolButton(UiR.drawable.ic_folder, stringResource(R.string.home_folder_manage), onManage)
    }
}

@Composable
private fun FilterChoice(isSelected: Boolean, text: String, onSelect: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    FilterChip(
        isSelected,
        onSelect,
        label = { Text(text, Modifier.padding(horizontal = 4.dp, vertical = 6.dp)) },
        modifier = Modifier.heightIn(min = 36.dp),
        shape = CircleShape,
        colors = FilterChipDefaults.filterChipColors(
            containerColor = colors.panel,
            labelColor = colors.onSurfaceVariant,
            selectedContainerColor = colors.primary,
            selectedLabelColor = colors.onPrimary,
        ),
        border = null,
    )
}

@Composable
private fun SortButton(sort: RecordingSort, onSort: (RecordingSort) -> Unit) {
    var isOpen by remember { mutableStateOf(false) }
    Box {
        ToolButton(UiR.drawable.ic_sort, stringResource(R.string.home_sort_now, stringResource(sort.label))) { isOpen = true }
        AppMenu(isOpen, { isOpen = false }) {
            RecordingSort.entries.forEach { option ->
                MenuItem(stringResource(option.label), { isOpen = false; onSort(option) }, isChosen = option == sort)
            }
        }
    }
}

@Composable
private fun ToolButton(@DrawableRes icon: Int, description: String, onClick: () -> Unit) {
    IconButton(onClick) { Icon(painterResource(icon), description, tint = MaterialTheme.colorScheme.onSurfaceVariant) }
}

private val RecordingSort.label: Int
    get() = when (this) {
        RecordingSort.NEWEST -> R.string.home_sort_newest
        RecordingSort.OLDEST -> R.string.home_sort_oldest
    }

/** 창의 가운데쯤에 놓되, 창이 낮거나 글자가 크면 글만큼 늘어나 목록처럼 밀어 볼 수 있다. */
@Composable
internal fun EmptyList(isNarrowed: Boolean, onImport: () -> Unit) {
    Column(
        Modifier
            .heightIn(min = LocalWindowInfo.current.containerDpSize.height * 0.6f)
            .fillMaxWidth()
            .padding(horizontal = 40.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val muted = MaterialTheme.colorScheme.onSurfaceVariant
        if (isNarrowed) {
            Text(
                stringResource(R.string.home_empty_filtered),
                color = muted, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge,
            )
        } else {
            Text(stringResource(R.string.home_empty_title), textAlign = TextAlign.Center, style = MaterialTheme.typography.headlineSmall)
            Text(
                stringResource(R.string.home_empty_body),
                color = muted, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge,
            )
            FilledTonalButton(onImport, Modifier.padding(top = 16.dp)) { Text(stringResource(R.string.home_empty_import)) }
        }
    }
}
