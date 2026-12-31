package app.malgyeol.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.malgyeol.core.ui.PageFrame
import app.malgyeol.core.ui.PanelPadding
import app.malgyeol.core.ui.ScreenPadding

/** 묶음 안에서 설명 아래에 고르기 칸처럼 폭을 다 쓰는 것을 두는 자리. */
@Composable
internal fun WideRow(content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.padding(PanelPadding), verticalArrangement = Arrangement.spacedBy(16.dp), content = content)

/** 위에서 아래로 늘어놓는 설정 화면. */
@Composable
internal fun SettingsPage(
    title: String,
    onClose: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    val scroll = rememberScrollState()
    PageFrame(title, isScrolled = scroll.canScrollBackward, onClose, actions) { insets ->
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(scroll)
                .padding(insets)
                .padding(horizontal = ScreenPadding)
                .padding(bottom = 24.dp),
            content = content,
        )
    }
}
