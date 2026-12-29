package app.malgyeol.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.malgyeol.core.ui.BackButton
import app.malgyeol.core.ui.PanelPadding
import app.malgyeol.core.ui.ScreenPadding

/** 제목과 뒤로 가기만 있는 화면 틀. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsFrame(title: String, onClose: () -> Unit, content: @Composable (PaddingValues) -> Unit) = Scaffold(
    topBar = { TopAppBar(title = { Text(title) }, navigationIcon = { BackButton(onClose) }) },
    content = content,
)

/** 묶음 안에서 설명 아래에 고르기 칸처럼 폭을 다 쓰는 것을 두는 자리. */
@Composable
internal fun WideRow(content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.padding(PanelPadding), verticalArrangement = Arrangement.spacedBy(16.dp), content = content)

/** 위에서 아래로 늘어놓는 설정 화면. */
@Composable
internal fun SettingsPage(title: String, onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) =
    SettingsFrame(title, onClose) { insets ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(insets)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = ScreenPadding)
                .padding(bottom = 24.dp),
            content = content,
        )
    }
