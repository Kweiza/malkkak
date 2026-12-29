package app.malgyeol.feature.home

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.malgyeol.core.common.clockText
import app.malgyeol.core.ui.BackButton
import app.malgyeol.core.ui.BarSearchField
import app.malgyeol.core.ui.Dock
import app.malgyeol.core.ui.DockButton
import app.malgyeol.core.ui.ScreenPadding
import app.malgyeol.core.ui.onRecord
import app.malgyeol.core.ui.record
import app.malgyeol.core.ui.tabular
import app.malgyeol.core.ui.R as UiR

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun HomeBar(
    count: Int?,
    hasCount: Boolean,
    hasTrash: Boolean,
    onTrash: () -> Unit,
    onWords: () -> Unit,
    onSettings: () -> Unit,
    scroll: TopAppBarScrollBehavior,
) {
    val type = MaterialTheme.typography
    // Material 의 높이(64, 152)는 고정이라 글자를 키우면 제목이 상태 표시줄과 칩에 닿는다. 글의 몫만 글자 크기를 따라가게 한다.
    val (folded, unfolded) = with(LocalDensity.current) {
        fun lines(vararg styles: TextStyle) = styles.fold(0.dp) { sum, style -> sum + style.lineHeight.toDp() }
        18.dp + lines(type.titleLarge, type.labelMedium) to 86.dp + lines(type.displaySmall, type.titleMedium)
    }
    LargeFlexibleTopAppBar(
        collapsedHeight = folded,
        expandedHeight = unfolded,
        title = { Text(stringResource(R.string.home_title)) },
        // 아직 읽는 중이어도 자리를 비워 둔다. 읽은 뒤에 목록이 밀려 내려가지 않는다.
        subtitle = if (hasCount) {
            { Text(count?.let { stringResource(R.string.home_count, it) }.orEmpty(), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        } else null,
        actions = {
            if (hasTrash) IconButton(onTrash) { Icon(painterResource(UiR.drawable.ic_delete), stringResource(R.string.trash_title)) }
            IconButton(onWords) { Icon(painterResource(UiR.drawable.ic_words), stringResource(R.string.home_words)) }
            IconButton(onSettings) { Icon(painterResource(UiR.drawable.ic_settings), stringResource(R.string.home_settings)) }
        },
        scrollBehavior = scroll,
        colors = TopAppBarDefaults.topAppBarColors(scrolledContainerColor = MaterialTheme.colorScheme.surface),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SearchBar(text: String, onChange: (String) -> Unit, onClose: () -> Unit) {
    val keyboard = LocalSoftwareKeyboardController.current
    TopAppBar(
        // 치는 대로 찾으므로 자판의 찾기 단추는 결과를 가리는 자판을 치우는 일만 한다.
        title = { BarSearchField(text, onChange, stringResource(R.string.home_search), onSearch = { keyboard?.hide() }) },
        navigationIcon = { BackButton(onClose, stringResource(R.string.home_search_close)) },
        actions = {
            if (text.isNotEmpty()) {
                IconButton({ onChange("") }) {
                    Icon(painterResource(UiR.drawable.ic_close), stringResource(R.string.home_search_clear))
                }
            }
        },
    )
}

/** 엄지 자리의 막대. 가운데가 녹음이고, 가져오기와 찾기가 양옆에 있다. 찾는 동안에는 녹음만 남는다. */
@Composable
internal fun HomeDock(
    isSearching: Boolean,
    isRecording: Boolean,
    elapsed: @Composable () -> Long,
    onRecord: () -> Unit,
    onImport: () -> Unit,
    onSearch: () -> Unit,
) {
    // 녹음 중에는 가운데 단추가 시계만큼 넓어진다. 글자가 크면 이름까지 둘 자리가 없고, 시계가 더 중요하다.
    val hasLabels = !isRecording || LocalDensity.current.fontScale <= LABELED_FONT_SCALE
    Dock(Modifier.padding(horizontal = ScreenPadding)) {
        if (!isSearching) {
            DockButton(
                UiR.drawable.ic_import, stringResource(R.string.home_dock_import).takeIf { hasLabels }, stringResource(R.string.home_import), onImport,
            )
        }
        RecordButton(isRecording, elapsed, onRecord, Modifier.weight(1f, fill = false))
        if (!isSearching) {
            DockButton(
                UiR.drawable.ic_search, stringResource(R.string.home_dock_search).takeIf { hasLabels }, stringResource(R.string.home_search), onSearch,
            )
        }
    }
}

private const val LABELED_FONT_SCALE = 1.3f

/** 녹음 중에는 시간을 보여 주고 녹음 화면으로 돌아가게 한다. */
@Composable
private fun RecordButton(isRecording: Boolean, elapsed: @Composable () -> Long, onClick: () -> Unit, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val open = stringResource(R.string.home_recording_open).takeIf { isRecording }
    Surface(
        onClick,
        modifier.animateContentSize().semantics {
            role = Role.Button
            if (open != null) onClick(open, action = null)
        },
        shape = CircleShape,
        color = colors.record,
        contentColor = colors.onRecord,
    ) {
        if (!isRecording) {
            Box(Modifier.size(64.dp), contentAlignment = Alignment.Center) {
                Icon(painterResource(UiR.drawable.ic_mic_fill), stringResource(R.string.home_record), Modifier.size(30.dp))
            }
            return@Surface
        }
        Row(
            Modifier.heightIn(min = 64.dp).padding(horizontal = 22.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(colors.onRecord))
            Text(clockText(elapsed()), style = MaterialTheme.typography.titleLarge.tabular, maxLines = 1)
            Text(
                stringResource(R.string.home_status_recording),
                Modifier.weight(1f, fill = false),
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
