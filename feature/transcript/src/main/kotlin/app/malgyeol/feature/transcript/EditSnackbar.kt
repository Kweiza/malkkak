package app.malgyeol.feature.transcript

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDefaults
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarVisuals
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/** 고친 것을 알리는 글. [offer] 가 있으면 그 아래에 이어서 권한다. */
internal class EditSnackbar(override val message: String, override val actionLabel: String?, val offer: WordOffer?) : SnackbarVisuals {
    override val duration = SnackbarDuration.Long
    override val withDismissAction = false
}

/** 방금 고친 말을 자주 쓰는 단어에 넣자는 권함. 답하지 않으면 알림과 함께 사라진다. */
internal class WordOffer(val question: String, val onAccept: () -> Unit)

/** [EditSnackbar] 를 띄우는 자리. 권하는 것이 있을 때만 단추가 둘이고, 「되돌리기」는 늘 오른쪽 끝에 있다. */
@Composable
internal fun EditSnackbarHost(state: SnackbarHostState) = SnackbarHost(state) { data ->
    val offer = (data.visuals as? EditSnackbar)?.offer
    if (offer == null) {
        Snackbar(data)
        return@SnackbarHost
    }
    val colors = ButtonDefaults.textButtonColors(contentColor = SnackbarDefaults.actionColor)
    Snackbar(
        Modifier.padding(12.dp),
        action = {
            FlowRow(horizontalArrangement = Arrangement.End) {
                TextButton({ data.dismiss(); offer.onAccept() }, colors = colors) { Text(stringResource(R.string.dictionary_offer_accept)) }
                data.visuals.actionLabel?.let { TextButton(data::performAction, colors = colors) { Text(it) } }
            }
        },
        actionOnNewLine = true,
    ) {
        // Snackbar 는 첫 줄의 높이를 정해 두어, 글자가 크면 위가 붙는다.
        Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(data.visuals.message)
            Text(offer.question)
        }
    }
}
