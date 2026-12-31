package app.malgyeol.feature.recording

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.malgyeol.core.audio.device.Microphone
import app.malgyeol.core.audio.device.MicrophoneKind
import app.malgyeol.core.audio.recorder.Memo
import app.malgyeol.core.audio.recorder.Recorder
import app.malgyeol.core.common.clockText
import app.malgyeol.core.ui.AppTextField
import app.malgyeol.core.ui.BottomSheet
import app.malgyeol.core.ui.RadioRow
import app.malgyeol.core.ui.SheetPadding
import app.malgyeol.core.ui.afterSheet
import app.malgyeol.core.ui.rememberSaving
import app.malgyeol.core.ui.R as UiR

internal fun MicrophoneKind?.orBuiltIn() = this ?: MicrophoneKind.BUILT_IN

/** 쓰는 중인 메모. 글은 창이 따로 남긴다. */
internal val MemoSaver = listSaver<Memo?, Any>(
    save = { memo -> memo?.run { listOf(recordingId, positionMillis, startedAtMillis) }.orEmpty() },
    restore = { if (it.isEmpty()) null else Memo(it[0] as String, it[1] as Long, it[2] as Long) },
)

/**
 * 메모를 쓰기 시작한 때의 위치에 붙는다. 다 쓸 때까지 걸린 시간만큼 뒤로 밀리지 않는다.
 *
 * 쓰는 동안에도 녹음기가 쥐고 있어([Recorder.memo]) 도중에 녹음이 끝나도 남는다.
 *
 * @param onSaved 다 적었다. 적는 사이에 창을 내려도 이것이 불리고, 적지 못하면 녹음기가 그대로 쥐고 있다.
 * @param onLeave 저장하지 않고 창을 내렸다. 녹음기가 쥔 글을 어떻게 할지 정한다.
 */
@Composable
internal fun MemoSheet(memo: Memo, recorder: Recorder, onSaved: () -> Unit, onLeave: () -> Unit) {
    var text by rememberSaveable(memo.startedAtMillis) { mutableStateOf(memo.text) }
    val saving = rememberSaving()
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    BottomSheet(stringResource(R.string.recording_memo_title, clockText(memo.positionMillis)), { if (saving.isLocked) onSaved() else onLeave() }) {
        val close = afterSheet(act = onSaved)
        Column(Modifier.padding(horizontal = SheetPadding), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            AppTextField(
                text, { text = it; recorder.holdMemo(memo.copy(text = it)) },
                Modifier.fillMaxWidth().focusRequester(focus),
                placeholder = stringResource(R.string.recording_memo_hint),
                minLines = 2,
                isLocked = saving.isLocked,
            )
            Button(
                { saving.start(close) { recorder.addMemo(memo.copy(text = text)) } },
                Modifier.fillMaxWidth().heightIn(min = 52.dp),
                enabled = text.isNotBlank(),
            ) { Text(stringResource(UiR.string.ui_save)) }
        }
    }
}

@Composable
internal fun MicrophoneSheet(
    microphones: List<Microphone>,
    selected: Microphone?,
    onSelect: (Microphone) -> Unit,
    onDismiss: () -> Unit,
) {
    BottomSheet(stringResource(R.string.recording_microphone), onDismiss) {
        Column(Modifier.selectableGroup()) {
            for (microphone in microphones) {
                RadioRow(
                    title = microphone.name ?: stringResource(microphone.kind.label()),
                    description = stringResource(R.string.recording_microphone_bluetooth_note).takeIf { microphone.kind == MicrophoneKind.BLUETOOTH },
                    isSelected = microphone.deviceId == selected?.deviceId,
                    inset = SheetPadding,
                    onSelect = afterSheet(first = { onSelect(microphone) }, act = onDismiss),
                )
            }
        }
    }
}
