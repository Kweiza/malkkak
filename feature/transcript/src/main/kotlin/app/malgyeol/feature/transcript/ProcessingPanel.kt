package app.malgyeol.feature.transcript

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.malgyeol.core.database.model.PauseReason
import app.malgyeol.core.database.model.ProcessingStatus
import app.malgyeol.core.inference.EngineFailure
import app.malgyeol.core.inference.TranscriptStyle
import app.malgyeol.core.processing.StartChoice
import app.malgyeol.core.processing.StartRefusal
import app.malgyeol.core.processing.label
import app.malgyeol.core.processing.message
import app.malgyeol.core.processing.title
import app.malgyeol.core.ui.AppDialog
import app.malgyeol.core.ui.ChoiceRow
import app.malgyeol.core.ui.DialogAction
import app.malgyeol.core.ui.DialogText
import app.malgyeol.core.ui.NoticeDialog
import app.malgyeol.core.ui.Panel
import app.malgyeol.core.ui.PanelPadding
import app.malgyeol.core.ui.ProgressLine
import app.malgyeol.core.ui.RecordOnlyPanel
import app.malgyeol.core.ui.SheetPadding
import app.malgyeol.core.ui.SwitchRow
import app.malgyeol.core.ui.TitleAndDescription
import app.malgyeol.core.ui.cancelAction
import app.malgyeol.core.ui.sizeText
import app.malgyeol.core.ui.tabular

/**
 * 전사를 시키는 데 필요한 것.
 *
 * @property canTranscribe 거짓이면 이 휴대폰은 녹음만 된다. 모델을 설치해도 전사하지 못한다.
 * @property wantsSpeakers 새로 전사하면 화자도 나누기로 해 두었다.
 * @property defaultStyle 새로 전사할 때 먼저 골라 두는 방식.
 * @property wordCount 이 녹음을 전사할 때 쓸 자주 쓰는 단어의 수.
 */
internal data class ProcessingSetup(
    val status: ProcessingStatus,
    val canTranscribe: Boolean,
    val hasModel: Boolean,
    val hasSpeakerModel: Boolean,
    val wantsSpeakers: Boolean,
    val defaultStyle: TranscriptStyle,
    val wordCount: Int,
) {
    val isMissingSpeakerModel: Boolean get() = wantsSpeakers && !hasSpeakerModel

    /** 글이 다 있어도 화자를 나누는 동안에는 고치지 못한다. 다 나누면 지워질 것을 새로 적게 된다. */
    val isWorking: Boolean get() = status is ProcessingStatus.Unfinished && !status.waitsForUser

    val canRestart: Boolean get() = canTranscribe && status != ProcessingStatus.None && !isWorking
}

/** 전사를 시키고, 어디쯤인지 보여 주고, 멈추고, 잇는 자리. 빠짐없이 끝난 뒤에는 없다. */
@Composable
internal fun ProcessingPanel(
    setup: ProcessingSetup,
    onStart: (StartChoice) -> Unit,
    onStop: () -> Unit,
    onResume: () -> Unit,
    onSeparateSpeakers: () -> Unit,
    onInstallModels: () -> Unit,
    onManageModels: () -> Unit,
) {
    val status = setup.status
    if (status is ProcessingStatus.Done && !status.isMissingSpeakers) return
    if (!setup.canTranscribe) return RecordOnlyPanel()
    Panel {
        Column(Modifier.padding(PanelPadding), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            when (status) {
                ProcessingStatus.None -> if (setup.hasModel) StartForm(setup.defaultStyle, setup.wordCount, onStart) else MissingModel(onInstallModels)
                is ProcessingStatus.Unfinished -> Progress(status, onStop, onResume, onInstallModels, onManageModels)
                is ProcessingStatus.Done -> MissingSpeakers(setup.hasSpeakerModel, onSeparateSpeakers, onInstallModels)
            }
        }
    }
}

private val WideButton = Modifier.fillMaxWidth().heightIn(min = 48.dp)

@Composable
private fun InstallModel(onClick: () -> Unit) = Button(onClick, WideButton) { Text(stringResource(R.string.transcript_install_model)) }

@Composable
private fun MissingModel(onInstallModels: () -> Unit) {
    TitleAndDescription(
        stringResource(R.string.transcript_model_missing_title), stringResource(R.string.transcript_model_missing_body),
    )
    InstallModel(onInstallModels)
}

/** 글은 다 옮겼지만 화자를 나누지 못했다. */
@Composable
private fun MissingSpeakers(hasModel: Boolean, onSeparate: () -> Unit, onInstallModels: () -> Unit) {
    TitleAndDescription(
        stringResource(R.string.transcript_speakers_missing_title),
        stringResource(if (hasModel) R.string.transcript_speakers_ready_body else R.string.transcript_speakers_missing_body),
    )
    if (hasModel) Button(onSeparate, WideButton) { Text(stringResource(R.string.transcript_separate)) }
    else InstallModel(onInstallModels)
}

@Composable
private fun StartForm(defaultStyle: TranscriptStyle, wordCount: Int, onStart: (StartChoice) -> Unit) {
    var choice by rememberSaveable(defaultStyle) { mutableStateOf(StartChoice(defaultStyle)) }
    TitleAndDescription(stringResource(R.string.transcript_waiting_title), stringResource(R.string.transcript_waiting_body))
    StartOptions(choice, wordCount) { choice = it }
    Button({ onStart(choice) }, WideButton) { Text(stringResource(R.string.transcript_start)) }
}

/** 전사할 때마다 고르는 것. 등록한 단어가 없으면 단어를 쓸지 묻지 않는다. */
@Composable
private fun StartOptions(choice: StartChoice, wordCount: Int, onChange: (StartChoice) -> Unit) {
    ChoiceRow(TranscriptStyle.entries, choice.style, { stringResource(it.label()) }, { onChange(choice.copy(style = it)) })
    if (wordCount > 0) {
        SwitchRow(
            stringResource(R.string.transcript_use_words), stringResource(R.string.transcript_use_words_body, wordCount),
            choice.usesWords, inset = 0.dp,
        ) { onChange(choice.copy(usesWords = it)) }
    }
}

@Composable
private fun Progress(
    status: ProcessingStatus.Unfinished,
    onStop: () -> Unit,
    onResume: () -> Unit,
    onInstallModels: () -> Unit,
    onManageModels: () -> Unit,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        TitleAndDescription(
            stringResource(status.title()), status.body()?.let { stringResource(it) }, Modifier.weight(1f),
            titleColor = if (status is ProcessingStatus.Failed) MaterialTheme.colorScheme.error else Color.Unspecified,
        )
        if (status.progress > 0) {
            Text(
                stringResource(R.string.transcript_percent, (status.progress * 100).toInt()),
                style = MaterialTheme.typography.titleMedium.tabular,
            )
        }
    }
    // 첫 조각이 끝나기 전에는 얼마나 왔는지 모른다.
    if (status.progress > 0 || status is ProcessingStatus.Running) ProgressLine(status.progress.takeIf { it > 0 })
    if (status.waitsForUser) {
        Button(onResume, WideButton) { Text(stringResource(R.string.transcript_resume)) }
    } else {
        // 기다리던 것이 되면 저절로 이어진다. 충전기는 기다리지 않아도 되고, 모델은 설치해야 온다.
        when ((status as? ProcessingStatus.Paused)?.reason) {
            PauseReason.CHARGER -> Button(onResume, WideButton) { Text(stringResource(R.string.transcript_start_now)) }
            PauseReason.MODEL -> InstallModel(onInstallModels)
            else -> Unit
        }
        TextButton(onStop, WideButton) { Text(stringResource(R.string.transcript_stop)) }
    }
    if (status is ProcessingStatus.Failed && status.failure in MODEL_FAILURES) {
        TextButton(onManageModels, WideButton) { Text(stringResource(R.string.transcript_open_models)) }
    }
}

/** 다시 하면 지금 결과가 지워진다. 방식을 바꾸려고 다시 하는 일이 많아 여기서 함께 고른다. */
@Composable
internal fun RestartDialog(defaultStyle: TranscriptStyle, wordCount: Int, onRestart: (StartChoice) -> Unit, onDismiss: () -> Unit) {
    var choice by rememberSaveable(defaultStyle) { mutableStateOf(StartChoice(defaultStyle)) }
    AppDialog(
        stringResource(R.string.transcript_restart_title), onDismiss,
        confirm = DialogAction(stringResource(R.string.transcript_restart_action), isDestructive = true) { onRestart(choice); onDismiss() },
        dismiss = cancelAction(onDismiss),
    ) {
        DialogText(stringResource(R.string.transcript_restart_body))
        Column(Modifier.padding(start = SheetPadding, top = 16.dp, end = SheetPadding)) { StartOptions(choice, wordCount) { choice = it } }
    }
}

/** 비우라고 적을 크기. [sizeText] 가 줄여 적지 않게 10MB 로 올린다. 적힌 만큼만 비워도 모자라지 않다. */
internal val StartRefusal.bytesToFree: Long get() = (shortBytes + 9_999_999) / 10_000_000 * 10_000_000

/** 다시 전사하지 않은 까닭과, 지운 것이 없다는 것을 알린다. */
@Composable
internal fun RefusalDialog(refusal: StartRefusal, onDismiss: () -> Unit) {
    val why = when (refusal.failure) {
        EngineFailure.STORAGE_FULL ->
            stringResource(R.string.transcript_refused_storage, LocalResources.current.sizeText(refusal.bytesToFree))
        EngineFailure.MODEL_MISSING -> stringResource(R.string.transcript_refused_model)
        else -> stringResource(refusal.failure.message())
    }
    NoticeDialog(stringResource(R.string.transcript_refused_title), stringResource(R.string.transcript_refused_body, why), onDismiss)
}

/** 화자를 나누기로 해 두었는데 그 모델이 없다. 몇십 분 걸려 전사한 뒤가 아니라 시작하기 전에 고르게 한다. */
@Composable
internal fun NoSpeakerModelDialog(onStart: () -> Unit, onInstallModels: () -> Unit, onDismiss: () -> Unit) = AppDialog(
    stringResource(R.string.transcript_no_speaker_model_title), onDismiss,
    confirm = DialogAction(stringResource(R.string.transcript_start_without_speakers)) { onDismiss(); onStart() },
    dismiss = DialogAction(stringResource(R.string.transcript_install_model)) { onDismiss(); onInstallModels() },
) { DialogText(stringResource(R.string.transcript_no_speaker_model_body)) }

private val MODEL_FAILURES = setOf(EngineFailure.MODEL_MISSING, EngineFailure.MODEL_UNUSABLE)

/** 저절로 이어지지 않아 사용자가 눌러야 하는 상태. */
internal val ProcessingStatus.waitsForUser: Boolean
    get() = when (this) {
        is ProcessingStatus.Failed, is ProcessingStatus.Cancelled -> true
        is ProcessingStatus.Paused -> reason == PauseReason.INTERRUPTED || reason == PauseReason.TIME_LIMIT
        else -> false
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
    EngineFailure.AUDIO_UNREADABLE -> R.string.transcript_failure_audio
    EngineFailure.STORAGE_FULL -> R.string.transcript_failure_storage
    EngineFailure.OUT_OF_MEMORY -> R.string.transcript_failure_memory
    // 전사를 못 하는 휴대폰은 여기까지 오지 않는다. 여기서는 엔진이 모델을 올리다 한 번 실패한 것이고, 바꿀 장치는 없다.
    EngineFailure.DEVICE_UNAVAILABLE,
    // GPU 로 열 때만 나는데, GPU 는 앱에서 고를 수 없다.
    EngineFailure.PRECISION_UNSAFE,
    EngineFailure.STATE_REJECTED, EngineFailure.INFERENCE_FAILED, EngineFailure.NPU_FAILED, EngineFailure.ENGINE_DIED,
    EngineFailure.ATTRIBUTION_FAILED, EngineFailure.INTERNAL,
    -> R.string.transcript_failure_other
}
