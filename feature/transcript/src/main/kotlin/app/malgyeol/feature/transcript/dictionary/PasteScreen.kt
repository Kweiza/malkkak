package app.malgyeol.feature.transcript.dictionary

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.malgyeol.core.database.model.PortableTerm
import app.malgyeol.core.ui.AppTextField
import app.malgyeol.core.ui.Note
import app.malgyeol.core.ui.PageFrame
import app.malgyeol.core.ui.ScreenPadding
import app.malgyeol.core.ui.rememberSaving
import app.malgyeol.feature.transcript.R

/**
 * 다른 곳에 적어 둔 목록을 통째로 붙여 넣는다.
 *
 * @param onImport 모두 넣었으면 true. 그때만 닫는다. 받지 않는 말이 있으면 그것만 칸에 남아 바로 고칠 수 있다.
 */
@Composable
internal fun PasteScreen(text: String, onChange: (String) -> Unit, onImport: suspend (List<PortableTerm>) -> Boolean, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    val saving = rememberSaving()
    val terms = remember(text) { text.toPastedTerms() }
    val scroll = rememberScrollState()
    PageFrame(
        stringResource(R.string.dictionary_paste), isScrolled = scroll.canScrollBackward, onClose,
        bottomBar = {
            Button(
                { saving.start(onClose) { onImport(terms) } },
                Modifier.fillMaxWidth().navigationBarsPadding().imePadding().padding(ScreenPadding).heightIn(min = 52.dp),
                enabled = terms.isNotEmpty(),
            ) {
                Text(if (terms.isEmpty()) stringResource(R.string.dictionary_add) else stringResource(R.string.dictionary_paste_action, terms.size))
            }
        },
    ) { insets ->
        Column(Modifier.fillMaxSize().padding(insets).verticalScroll(scroll).padding(horizontal = ScreenPadding)) {
            Note(stringResource(R.string.dictionary_paste_note))
            AppTextField(
                text, onChange, Modifier.fillMaxWidth(),
                placeholder = stringResource(R.string.dictionary_paste_example), minLines = 8, isLocked = saving.isLocked,
            )
        }
    }
}
