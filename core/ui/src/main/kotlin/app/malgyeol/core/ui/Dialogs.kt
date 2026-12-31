package app.malgyeol.core.ui

import android.view.Gravity
import android.view.Window
import android.view.WindowInsets.Type.systemBars
import android.view.WindowManager.LayoutParams
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider

/** 대화창과 시트 뒤를 어둡게 하는 정도. 둘이 같아야 한 층으로 보인다. */
internal const val DIM = 0.45f

/** 대화창의 단추 하나. */
class DialogAction(val text: String, val isEnabled: Boolean = true, val isDestructive: Boolean = false, val onClick: () -> Unit)

/**
 * 대화창의 틀. 엄지가 닿게 화면 아래쪽에 띄우고, 단추는 폭을 나눠 가져 넓게 눌린다.
 *
 * @param confirm 오른쪽 단추. 고르는 것만으로 일이 끝나는 창이면 비운다.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppDialog(
    title: String,
    onDismiss: () -> Unit,
    confirm: DialogAction?,
    dismiss: DialogAction? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    BasicAlertDialog(
        onDismiss,
        // 열리면 TalkBack 이 이름부터 읽는다. 이름표 없는 입력칸도 무엇을 적는 자리인지 안다.
        Modifier.semantics { paneTitle = title },
        DialogProperties(usePlatformDefaultWidth = false),
    ) {
        var hasFocus by remember { mutableStateOf(false) }
        (LocalView.current.parent as? DialogWindowProvider)?.let { BottomWindow(it.window, isTyping = hasFocus) }
        Surface(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 16.dp).onFocusChanged { hasFocus = it.hasFocus },
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Column(Modifier.padding(top = SheetPadding, bottom = 12.dp)) {
                Text(
                    title,
                    Modifier.padding(horizontal = SheetPadding).semantics { heading() },
                    style = MaterialTheme.typography.titleLarge,
                )
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(top = 12.dp), content = content)
                Row(
                    Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    for (action in listOfNotNull(dismiss, confirm)) DialogButton(action, Modifier.weight(1f))
                }
            }
        }
    }
}

/**
 * [window] 를 화면 아래쪽에 둔다.
 *
 * 이 창의 칸에 글을 적을 때만 자판을 피한다. 뒤 화면의 자판은 창이 뜨면 내려가므로, 그것을 피해 뜨면 보이던 단추가
 * 누르기 전에 아래로 옮겨 간다.
 */
@Composable
private fun BottomWindow(window: Window, isTyping: Boolean) {
    val original = remember(window) { LayoutParams().apply { copyFrom(window.attributes) } }
    SideEffect {
        window.attributes = LayoutParams().apply {
            copyFrom(original)
            gravity = Gravity.BOTTOM
            dimAmount = DIM
            // 정하지 않으면 시스템이 창을 자판 위로 올리기만 한다. 여기에 ime() 를 더해 피하면 올린 뒤 모자란 만큼 줄여서,
            // 가로 화면에서는 적는 칸이 거의 남지 않는다.
            if (!isTyping) fitInsetsTypes = systemBars()
        }
    }
}

@Composable
private fun DialogButton(action: DialogAction, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    TextButton(
        action.onClick,
        modifier.heightIn(min = 48.dp),
        enabled = action.isEnabled,
        colors = ButtonDefaults.textButtonColors(contentColor = if (action.isDestructive) colors.error else colors.primary),
    ) { Text(action.text, textAlign = TextAlign.Center) }
}

/** 대화창 안의 설명. */
@Composable
fun DialogText(text: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Text(text, Modifier.padding(horizontal = SheetPadding), color = color, style = MaterialTheme.typography.bodyLarge)
}

@Composable
fun cancelAction(onDismiss: () -> Unit) = DialogAction(stringResource(R.string.ui_cancel), onClick = onDismiss)

/** 알리기만 하고 「확인」으로 닫는다. */
@Composable
fun NoticeDialog(title: String, body: String, onClose: () -> Unit) {
    AppDialog(title, onClose, DialogAction(stringResource(R.string.ui_ok), onClick = onClose)) { DialogText(body) }
}

/** 되돌릴 수 없는 일을 묻는다. */
@Composable
fun DestructiveDialog(title: String, body: String, action: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AppDialog(
        title, onDismiss,
        confirm = DialogAction(action, isDestructive = true) { onConfirm(); onDismiss() },
        dismiss = cancelAction(onDismiss),
    ) { DialogText(body) }
}

/**
 * 이름 하나를 받는다. 빈 이름으로는 저장할 수 없다.
 *
 * @param onSave 적었으면 true. 그때만 [onDismiss] 로 닫는다.
 */
@Composable
fun NameDialog(title: String, initial: String, onSave: suspend (String) -> Boolean, onDismiss: () -> Unit, error: String? = null) {
    var name by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length)))
    }
    val canSave = name.text.isNotBlank()
    val saving = rememberSaving()
    val save = { saving.start(onDismiss) { onSave(name.text) } }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AppDialog(
        title, onDismiss,
        confirm = DialogAction(stringResource(R.string.ui_save), canSave, onClick = save),
        dismiss = cancelAction(onDismiss),
    ) {
        AppTextField(
            name,
            onValueChange = { name = it },
            modifier = Modifier.padding(horizontal = SheetPadding).fillMaxWidth().focusRequester(focus),
            singleLine = true,
            error = error,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (canSave) save() }),
            isLocked = saving.isLocked,
        )
    }
}
