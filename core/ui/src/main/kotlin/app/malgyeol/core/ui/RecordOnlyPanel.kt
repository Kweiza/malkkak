package app.malgyeol.core.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource

/** 전사를 못 하는 휴대폰에서 전사를 시키거나 모델을 받는 자리에 대신 놓는다. 누를 것이 없다. */
@Composable
fun RecordOnlyPanel() = Panel {
    TitleAndDescription(
        stringResource(R.string.ui_record_only_title), stringResource(R.string.ui_record_only_body), Modifier.padding(PanelPadding),
    )
}
