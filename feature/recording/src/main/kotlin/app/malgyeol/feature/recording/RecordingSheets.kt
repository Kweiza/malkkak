package app.malgyeol.feature.recording

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.malgyeol.core.audio.device.Microphone
import app.malgyeol.core.audio.device.MicrophoneKind
import app.malgyeol.core.common.clockText
import app.malgyeol.core.ui.TitleAndDescription
import kotlinx.coroutines.launch
import app.malgyeol.core.ui.R as UiR

internal fun MicrophoneKind?.orBuiltIn() = this ?: MicrophoneKind.BUILT_IN

/** 메모를 쓰기 시작한 때의 위치에 붙는다. 다 쓸 때까지 걸린 시간만큼 뒤로 밀리지 않는다. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MemoSheet(positionMillis: Long, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    val sheet = rememberBottomSheetState(SheetValue.Hidden, enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded))
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    ModalBottomSheet(onDismiss, sheetState = sheet) {
        Column(
            Modifier.padding(horizontal = 20.dp).padding(bottom = 20.dp).imePadding(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                stringResource(R.string.recording_memo_title, clockText(positionMillis)),
                style = MaterialTheme.typography.titleMedium,
            )
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
                placeholder = { Text(stringResource(R.string.recording_memo_hint)) },
                minLines = 2,
                maxLines = 6,
            )
            Button(
                onClick = {
                    onSave(text)
                    scope.launch { sheet.hide() }.invokeOnCompletion { onDismiss() }
                },
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                enabled = text.isNotBlank(),
            ) { Text(stringResource(UiR.string.ui_save)) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MicrophoneSheet(
    microphones: List<Microphone>,
    selected: Microphone?,
    onSelect: (Microphone) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismiss) {
        Column(Modifier.padding(bottom = 20.dp).selectableGroup()) {
            Text(
                stringResource(R.string.recording_microphone),
                Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                style = MaterialTheme.typography.titleMedium,
            )
            microphones.forEach { microphone ->
                val isSelected = microphone.deviceId == selected?.deviceId
                val isBluetooth = microphone.kind == MicrophoneKind.BLUETOOTH
                Row(
                    Modifier
                        .fillMaxWidth()
                        .selectable(isSelected, role = Role.RadioButton) { onSelect(microphone); onDismiss() }
                        .heightIn(min = 60.dp)
                        .padding(horizontal = 24.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Icon(painterResource(microphone.kind.icon()), null)
                    TitleAndDescription(
                        title = microphone.name ?: stringResource(microphone.kind.label()),
                        description = if (isBluetooth) {
                            stringResource(R.string.recording_microphone_bluetooth_note)
                        } else {
                            null
                        },
                        modifier = Modifier.weight(1f),
                    )
                    if (isSelected) Icon(painterResource(UiR.drawable.ic_check), null)
                }
            }
        }
    }
}
