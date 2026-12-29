package app.malgyeol.feature.transcript

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.malgyeol.core.database.model.PauseReason
import app.malgyeol.core.database.model.ProcessingStatus
import app.malgyeol.core.database.model.RunStage
import app.malgyeol.core.inference.EngineFailure
import app.malgyeol.core.inference.TranscriptStyle
import app.malgyeol.core.processing.label
import app.malgyeol.core.processing.message
import app.malgyeol.core.ui.ChoiceRow
import app.malgyeol.core.ui.Panel
import app.malgyeol.core.ui.TitleAndDescription
import app.malgyeol.core.ui.tabular
import app.malgyeol.core.ui.R as UiR

/** 전사를 시키고, 어디쯤인지 보여 주고, 멈추고, 잇는 자리. 끝난 뒤에는 없다. */
@Composable
internal fun ProcessingPanel(
    status: ProcessingStatus,
    hasModel: Boolean,
    defaultStyle: TranscriptStyle,
    onStart: (TranscriptStyle) -> Unit,
    onStop: () -> Unit,
    onResume: () -> Unit,
    onOpenModels: () -> Unit,
) {
    if (status == ProcessingStatus.Done) return
    Panel {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            when (status) {
                ProcessingStatus.None -> if (hasModel) StartForm(defaultStyle, onStart) else MissingModel(onOpenModels)
                is ProcessingStatus.Unfinished -> Progress(status, onStop, onResume, onOpenModels)
                ProcessingStatus.Done -> Unit
            }
        }
    }
}

@Composable
private fun MissingModel(onOpenModels: () -> Unit) {
    TitleAndDescription(
        stringResource(R.string.transcript_model_missing_title), stringResource(R.string.transcript_model_missing_body),
    )
    Button(onOpenModels, Modifier.fillMaxWidth()) { Text(stringResource(R.string.transcript_open_models)) }
}

@Composable
private fun StartForm(defaultStyle: TranscriptStyle, onStart: (TranscriptStyle) -> Unit) {
    var style by rememberSaveable(defaultStyle) { mutableStateOf(defaultStyle) }
    TitleAndDescription(stringResource(R.string.transcript_waiting_title), stringResource(R.string.transcript_waiting_body))
    StylePicker(style) { style = it }
    Button({ onStart(style) }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.transcript_start)) }
}

@Composable
private fun StylePicker(chosen: TranscriptStyle, onChoose: (TranscriptStyle) -> Unit) =
    ChoiceRow(TranscriptStyle.entries, chosen, { stringResource(it.label()) }, onChoose)

@Composable
private fun Progress(
    status: ProcessingStatus.Unfinished,
    onStop: () -> Unit,
    onResume: () -> Unit,
    onOpenModels: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        TitleAndDescription(stringResource(status.title), status.body()?.let { stringResource(it) }, Modifier.weight(1f))
        if (status.progress > 0) {
            Text(
                stringResource(R.string.transcript_percent, (status.progress * 100).toInt()),
                style = MaterialTheme.typography.titleMedium.tabular,
            )
        }
    }
    val bar = Modifier.fillMaxWidth()
    when {
        // 첫 조각이 끝나기 전에는 얼마나 왔는지 모른다.
        status is ProcessingStatus.Running && status.progress == 0f -> LinearProgressIndicator(bar)
        status.progress > 0 -> LinearProgressIndicator({ status.progress }, bar)
    }
    if (status.waitsForUser) {
        Button(onResume, Modifier.fillMaxWidth()) { Text(stringResource(R.string.transcript_resume)) }
    } else {
        // 충전기를 기다리는 중이다. 연결하면 저절로 이어지지만 기다리지 않아도 된다.
        if (status is ProcessingStatus.Paused && status.reason == PauseReason.CHARGER) {
            Button(onResume, Modifier.fillMaxWidth()) { Text(stringResource(R.string.transcript_start_now)) }
        }
        TextButton(onStop, Modifier.fillMaxWidth()) { Text(stringResource(R.string.transcript_stop)) }
    }
    if (status is ProcessingStatus.Failed && status.failure in MODEL_FAILURES) {
        TextButton(onOpenModels, Modifier.fillMaxWidth()) { Text(stringResource(R.string.transcript_open_models)) }
    }
}

/** 다시 하면 지금 결과가 지워진다. 방식을 바꾸려고 다시 하는 일이 많아 여기서 함께 고른다. */
@Composable
internal fun RestartDialog(defaultStyle: TranscriptStyle, onRestart: (TranscriptStyle) -> Unit, onDismiss: () -> Unit) {
    var style by rememberSaveable(defaultStyle) { mutableStateOf(defaultStyle) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.transcript_restart_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(stringResource(R.string.transcript_restart_body))
                StylePicker(style) { style = it }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onRestart(style); onDismiss() },
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { Text(stringResource(R.string.transcript_restart_action)) }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(UiR.string.ui_cancel)) } },
    )
}

private val MODEL_FAILURES = setOf(EngineFailure.MODEL_MISSING, EngineFailure.MODEL_UNUSABLE)

/** 저절로 이어지지 않아 사용자가 눌러야 하는 상태. */
internal val ProcessingStatus.waitsForUser: Boolean
    get() = when (this) {
        is ProcessingStatus.Failed, is ProcessingStatus.Cancelled -> true
        is ProcessingStatus.Paused -> reason == PauseReason.INTERRUPTED || reason == PauseReason.TIME_LIMIT
        else -> false
    }

private val ProcessingStatus.Unfinished.title: Int
    @StringRes get() = when (this) {
        is ProcessingStatus.Queued -> R.string.transcript_queued
        is ProcessingStatus.Paused -> if (reason == PauseReason.CHARGER) R.string.transcript_waits_for_charger else R.string.transcript_paused
        is ProcessingStatus.Cancelled -> R.string.transcript_cancelled
        is ProcessingStatus.Running -> when (stage) {
            RunStage.TRANSCRIBE -> R.string.transcript_transcribing
            RunStage.DIARIZE -> R.string.transcript_diarizing
        }
        is ProcessingStatus.Failed -> when (stage) {
            RunStage.TRANSCRIBE -> R.string.transcript_transcribe_failed
            RunStage.DIARIZE -> R.string.transcript_diarize_failed
        }
    }

@StringRes
private fun ProcessingStatus.Unfinished.body(): Int? = when (this) {
    is ProcessingStatus.Paused -> reason.message()
    is ProcessingStatus.Cancelled -> R.string.transcript_cancelled_body
    is ProcessingStatus.Failed -> failure.message()
    is ProcessingStatus.Queued, is ProcessingStatus.Running -> null
}

@StringRes
private fun EngineFailure.message(): Int = when (this) {
    EngineFailure.MODEL_MISSING -> R.string.transcript_failure_model_missing
    EngineFailure.MODEL_UNUSABLE -> R.string.transcript_failure_model_unusable
    EngineFailure.DEVICE_UNAVAILABLE -> R.string.transcript_failure_device
    EngineFailure.PRECISION_UNSAFE -> R.string.transcript_failure_precision
    EngineFailure.AUDIO_UNREADABLE -> R.string.transcript_failure_audio
    EngineFailure.STORAGE_FULL -> R.string.transcript_failure_storage
    EngineFailure.OUT_OF_MEMORY -> R.string.transcript_failure_memory
    EngineFailure.STATE_REJECTED, EngineFailure.INFERENCE_FAILED, EngineFailure.ENGINE_DIED,
    EngineFailure.ATTRIBUTION_FAILED, EngineFailure.INTERNAL,
    -> R.string.transcript_failure_other
}
