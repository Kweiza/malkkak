package app.malgyeol.core.ui

import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource

/** 화면 왼쪽 위의 뒤로 단추. 하는 일이 다르면 [description] 으로 읽어 줄 말을 바꾼다. */
@Composable
fun BackButton(onClick: () -> Unit, description: String = stringResource(R.string.ui_back)) {
    IconButton(onClick) { Icon(painterResource(R.drawable.ic_arrow_back), description) }
}
