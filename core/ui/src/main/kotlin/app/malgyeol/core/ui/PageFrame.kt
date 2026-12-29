package app.malgyeol.core.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable

/**
 * 제목과 뒤로 가기가 있는 화면 틀.
 *
 * @param isScrolled 글이 위쪽 막대 밑으로 지나가고 있다.
 * @param search 있으면 제목 자리에 놓는 찾기 칸.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PageFrame(
    title: String,
    isScrolled: Boolean,
    onClose: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
    snackbar: @Composable () -> Unit = {},
    search: (@Composable () -> Unit)? = null,
    content: @Composable (PaddingValues) -> Unit,
) = Scaffold(
    topBar = {
        ScrolledUnder(isScrolled) {
            TopAppBar(title = { if (search != null) search() else Text(title) }, navigationIcon = { BackButton(onClose) }, actions = actions)
        }
    },
    bottomBar = bottomBar,
    snackbarHost = snackbar,
    content = content,
)
