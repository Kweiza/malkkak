package app.malgyeol.feature.home

import android.content.res.Resources
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.malgyeol.core.importer.ImportItem
import app.malgyeol.core.importer.ImportProblem
import app.malgyeol.core.importer.ImportQueue
import app.malgyeol.core.importer.ImportStatus
import app.malgyeol.core.importer.Shortfall
import app.malgyeol.core.ui.Panel
import app.malgyeol.core.ui.ScreenPadding
import app.malgyeol.core.ui.durationText
import app.malgyeol.core.ui.tabular
import app.malgyeol.core.ui.R as UiR

/**
 * 가져오는 파일들. 끝난 뒤에도 사용자가 닫을 때까지 결과를 보여 준다.
 *
 * 가져온 녹음은 녹음한 날짜 자리에 들어가므로 목록에서 바로 보이지 않을 수 있다. 그래서 여기서 바로 열 수 있게 한다.
 */
@Composable
internal fun ImportPanel(items: List<ImportItem>, queue: ImportQueue, onOpen: (recordingId: String) -> Unit) {
    if (items.isEmpty()) return
    Panel(Modifier.padding(horizontal = ScreenPadding, vertical = 8.dp)) {
        Row(Modifier.padding(start = 20.dp, end = 8.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.home_import_title),
                Modifier.weight(1f).semantics { heading() },
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (items.all(ImportItem::isSettled)) {
                TextButton(queue::dismissSettled) { Text(stringResource(R.string.home_import_close)) }
            } else {
                TextButton(queue::cancelAll) { Text(stringResource(R.string.home_import_cancel_all)) }
            }
        }
        LazyColumn(Modifier.heightIn(max = 280.dp).padding(bottom = 8.dp)) {
            items(items, key = ImportItem::id) { item ->
                ImportRow(item, onOpen = { onOpen(item.id) }, onCancel = { queue.cancel(item.id) })
            }
        }
    }
}

@Composable
private fun ImportRow(item: ImportItem, onOpen: () -> Unit, onCancel: () -> Unit) {
    val status = item.status
    val row = Modifier.fillMaxWidth()
    Row(
        if (status is ImportStatus.Done) row.clickable(onClickLabel = stringResource(R.string.home_import_open), onClick = onOpen) else row,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            Modifier.weight(1f).padding(start = 20.dp, end = if (item.isSettled) 20.dp else 4.dp, top = 10.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(item.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                LocalResources.current.statusText(status),
                style = MaterialTheme.typography.bodyMedium.tabular,
                color = MaterialTheme.colorScheme.run { if (status is ImportStatus.Failed) error else onSurfaceVariant },
            )
            if (status is ImportStatus.Working) {
                val bar = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                val fraction = status.fraction
                if (fraction == null) LinearProgressIndicator(bar) else LinearProgressIndicator({ fraction }, bar)
            }
        }
        if (!item.isSettled) {
            IconButton(onCancel) {
                Icon(
                    painterResource(UiR.drawable.ic_close),
                    stringResource(R.string.home_import_cancel, item.name),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

internal fun Resources.statusText(status: ImportStatus): String = when (status) {
    ImportStatus.Waiting -> getString(R.string.home_import_waiting)
    is ImportStatus.Working -> {
        val fraction = status.fraction
        if (fraction == null) getString(R.string.home_import_working_length, durationText(status.decodedMillis))
        else getString(R.string.home_import_working, (fraction * 100).toInt())
    }
    is ImportStatus.Done -> {
        val length = durationText(status.durationMillis)
        when (val shortfall = status.shortfall) {
            null -> getString(R.string.home_import_done, length)
            Shortfall.Broken -> getString(R.string.home_import_done_broken, length)
            is Shortfall.Shorter -> getString(R.string.home_import_done_shorter, length, durationText(shortfall.declaredMillis))
        }
    }
    is ImportStatus.Failed -> getString(
        when (status.problem) {
            ImportProblem.UNREADABLE -> R.string.home_import_failed_unreadable
            ImportProblem.NO_AUDIO -> R.string.home_import_failed_no_audio
            ImportProblem.UNSUPPORTED -> R.string.home_import_failed_unsupported
            ImportProblem.NO_SPACE -> R.string.home_import_failed_space
            ImportProblem.TIME_LIMIT -> R.string.home_import_failed_time
            ImportProblem.NOT_SAVED -> R.string.home_import_failed_save
        },
    )
}
