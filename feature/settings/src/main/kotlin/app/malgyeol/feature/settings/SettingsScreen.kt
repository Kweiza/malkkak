package app.malgyeol.feature.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.malgyeol.core.audio.settings.CaptureSettings
import app.malgyeol.core.audio.settings.VoiceProcessing
import app.malgyeol.core.common.EngineSupport
import app.malgyeol.core.database.DictionaryRepository
import app.malgyeol.core.inference.ComputeDevice
import app.malgyeol.core.inference.ModelRole
import app.malgyeol.core.inference.TranscriptStyle
import app.malgyeol.core.inference.VerifiedModels
import app.malgyeol.core.processing.AutoTranscription
import app.malgyeol.core.processing.ProcessingSettings
import app.malgyeol.core.processing.SpokenLanguage
import app.malgyeol.core.processing.Transcriber
import app.malgyeol.core.processing.TranscriptDefaults
import app.malgyeol.core.processing.label
import app.malgyeol.core.ui.BottomSheet
import app.malgyeol.core.ui.ChoiceRow
import app.malgyeol.core.ui.LinkRow
import app.malgyeol.core.ui.Note
import app.malgyeol.core.ui.Panel
import app.malgyeol.core.ui.PanelDivider
import app.malgyeol.core.ui.PanelPadding
import app.malgyeol.core.ui.RadioRow
import app.malgyeol.core.ui.RecordOnlyPanel
import app.malgyeol.core.ui.SectionTitle
import app.malgyeol.core.ui.SheetPadding
import app.malgyeol.core.ui.SwitchRow
import app.malgyeol.core.ui.TitleAndDescription
import app.malgyeol.core.ui.afterSheet
import app.malgyeol.feature.settings.lock.AppLock
import app.malgyeol.feature.settings.lock.LockSwitch
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** 앱 모듈만 아는 값. 화면은 이것으로 어느 판인지 보여 준다. */
data class AppEdition(val versionName: String, val canUseNetwork: Boolean)

/**
 * @property missing 지금 고른 대로 전사하는 데 모자란 모델. 하나라도 없으면 저절로 전사하지 못한다.
 * @property startsWhileRecording 녹음하면서 미리 전사할지. 지금 NPU 로 전사하지 않으면 고를 수 없어 null 이다.
 * @property wordCount 등록한 자주 쓰는 단어의 수.
 */
data class TranscriptionChoices(
    val auto: AutoTranscription,
    val startsWhileRecording: Boolean?,
    val defaults: TranscriptDefaults,
    val missing: ModelRole?,
    val wordCount: Int,
)

/** 설정에서 여는 화면. */
enum class SettingsPlace { MODELS, WORDS, STORAGE, LICENSES, DIAGNOSTICS }

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val settings: CaptureSettings,
    private val processingSettings: ProcessingSettings,
    transcriber: Transcriber,
    models: VerifiedModels,
    dictionary: DictionaryRepository,
    val lock: AppLock,
    val edition: AppEdition,
    engines: EngineSupport,
) : ViewModel() {
    val canTranscribe: Boolean = engines.canTranscribe()

    val processing: StateFlow<VoiceProcessing> = settings.preferences.map { it.processing }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), VoiceProcessing())

    /** 읽기 전이면 null. */
    val transcription: StateFlow<TranscriptionChoices?> = combine(
        processingSettings.autoTranscription,
        combine(processingSettings.startsWhileRecording, transcriber.device) { isOn, device -> isOn.takeIf { device == ComputeDevice.NPU } },
        processingSettings.defaults,
        combine(ModelRole.entries.map { role -> models.observe(role).map { role to it } }) { it.toMap() },
        dictionary.observe(),
    ) { auto, startsWhileRecording, defaults, installed, words ->
        TranscriptionChoices(
            auto, startsWhileRecording, defaults, defaults.neededModels.firstOrNull { installed[it] == null }, words.size,
        )
    }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun changeProcessing(change: VoiceProcessing.() -> VoiceProcessing) {
        viewModelScope.launch { settings.changeProcessing(change) }
    }

    fun setAuto(auto: AutoTranscription) {
        viewModelScope.launch { processingSettings.setAutoTranscription(auto) }
    }

    fun setStartsWhileRecording(isOn: Boolean) {
        viewModelScope.launch { processingSettings.setStartsWhileRecording(isOn) }
    }

    fun changeDefaults(change: TranscriptDefaults.() -> TranscriptDefaults) {
        viewModelScope.launch { processingSettings.changeDefaults(change) }
    }
}

/** @param updates 「앱 정보」의 버전 아래에 이어 놓을 줄. 새 버전을 확인하지 않는 판에서는 아무것도 그리지 않는다. */
@Composable
fun SettingsRoute(
    onClose: () -> Unit,
    onOpen: (SettingsPlace) -> Unit,
    updates: @Composable () -> Unit,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val processing by viewModel.processing.collectAsStateWithLifecycle()
    val transcription by viewModel.transcription.collectAsStateWithLifecycle()
    SettingsPage(stringResource(R.string.settings_title), onClose) {
        // 자주 바꾸는 것부터 놓는다. 읽기 전에 아래 것만 먼저 그리면 곧 밀려 내려간다.
        val shown = transcription ?: return@SettingsPage
        SectionTitle(stringResource(R.string.settings_section_transcription))
        if (viewModel.canTranscribe) {
            Transcription(shown, viewModel::setAuto, viewModel::setStartsWhileRecording, viewModel::changeDefaults, onOpen)
        } else {
            RecordOnlyPanel()
        }
        SectionTitle(stringResource(R.string.settings_section_processing))
        Capture(processing, viewModel::changeProcessing)
        SectionTitle(stringResource(R.string.settings_section_privacy))
        Panel {
            LockSwitch(viewModel.lock)
            PanelDivider()
            LinkRow(stringResource(R.string.settings_storage_title), stringResource(R.string.settings_storage_body)) {
                onOpen(SettingsPlace.STORAGE)
            }
        }
        Note(stringResource(if (viewModel.edition.canUseNetwork) R.string.settings_online_note else R.string.settings_offline_note))
        SectionTitle(stringResource(R.string.settings_section_about))
        Panel {
            TitleAndDescription(stringResource(R.string.settings_version), viewModel.edition.versionName, Modifier.padding(PanelPadding))
            updates()
            PanelDivider()
            LinkRow(stringResource(R.string.licenses_title), stringResource(R.string.settings_licenses_body)) {
                onOpen(SettingsPlace.LICENSES)
            }
        }
        SectionTitle(stringResource(R.string.settings_section_developer))
        Panel {
            LinkRow(stringResource(R.string.diag_title), stringResource(R.string.settings_diag_body)) {
                onOpen(SettingsPlace.DIAGNOSTICS)
            }
        }
    }
}

@Composable
private fun Capture(processing: VoiceProcessing, onChange: (VoiceProcessing.() -> VoiceProcessing) -> Unit) {
    Panel {
        SwitchRow(
            stringResource(R.string.settings_noise_title), stringResource(R.string.settings_noise_body), processing.noiseSuppression,
        ) { isOn -> onChange { copy(noiseSuppression = isOn) } }
        PanelDivider()
        SwitchRow(
            stringResource(R.string.settings_gain_title), stringResource(R.string.settings_gain_body), processing.automaticGain,
        ) { isOn -> onChange { copy(automaticGain = isOn) } }
        PanelDivider()
        SwitchRow(
            stringResource(R.string.settings_echo_title), stringResource(R.string.settings_echo_body), processing.echoCancellation,
        ) { isOn -> onChange { copy(echoCancellation = isOn) } }
    }
    Note(stringResource(R.string.settings_processing_note))
}

@Composable
private fun Transcription(
    choices: TranscriptionChoices,
    onAuto: (AutoTranscription) -> Unit,
    onWhileRecording: (Boolean) -> Unit,
    onDefaults: (TranscriptDefaults.() -> TranscriptDefaults) -> Unit,
    onOpen: (SettingsPlace) -> Unit,
) {
    val (auto, startsWhileRecording, defaults, missing, wordCount) = choices
    var isPickingLanguage by rememberSaveable { mutableStateOf(false) }
    Panel {
        val installed = when (missing) {
            // NPU 에 올릴 모델은 없어도 된다. 모자란 것으로 치지 않는다.
            null, ModelRole.NPU_ENCODER -> R.string.settings_models_ready
            ModelRole.TRANSCRIPTION -> R.string.settings_models_missing
            ModelRole.DIARIZATION -> R.string.settings_models_missing_speakers
        }
        LinkRow(stringResource(R.string.settings_models_title), stringResource(installed)) { onOpen(SettingsPlace.MODELS) }
        PanelDivider()
        WideRow {
            val body = when (missing) {
                ModelRole.TRANSCRIPTION -> R.string.settings_auto_no_model
                // 화자 나누기 모델만 없으면 글은 저절로 옮긴다. 없다는 말은 바로 위 줄에 있다.
                ModelRole.DIARIZATION, ModelRole.NPU_ENCODER, null -> auto.body
            }
            TitleAndDescription(stringResource(R.string.settings_auto_title), stringResource(body))
            ChoiceRow(AutoTranscription.entries, auto, { stringResource(it.label) }, onAuto)
        }
        if (startsWhileRecording != null) {
            PanelDivider()
            val body = if (auto == AutoTranscription.OFF) R.string.settings_early_no_auto else R.string.settings_early_body
            SwitchRow(stringResource(R.string.settings_early_title), stringResource(body), startsWhileRecording, onWhileRecording)
        }
    }
    Note(stringResource(R.string.settings_auto_note))
    Panel {
        LinkRow(stringResource(R.string.settings_language_title), stringResource(defaults.language.label)) { isPickingLanguage = true }
        PanelDivider()
        WideRow {
            TitleAndDescription(stringResource(R.string.settings_style_title), stringResource(R.string.settings_style_body))
            ChoiceRow(TranscriptStyle.entries, defaults.style, { stringResource(it.label()) }, { style -> onDefaults { copy(style = style) } })
        }
        PanelDivider()
        SwitchRow(
            stringResource(R.string.settings_speakers_title), stringResource(R.string.settings_speakers_body), defaults.hasSpeakers,
        ) { isOn -> onDefaults { copy(hasSpeakers = isOn) } }
        PanelDivider()
        SwitchRow(
            stringResource(R.string.settings_rehear_title), stringResource(R.string.settings_rehear_body), defaults.rehearsMissed,
        ) { isOn -> onDefaults { copy(rehearsMissed = isOn) } }
        PanelDivider()
        LinkRow(
            stringResource(R.string.settings_words_title),
            if (wordCount == 0) stringResource(R.string.settings_words_none) else stringResource(R.string.settings_words_count, wordCount),
        ) { onOpen(SettingsPlace.WORDS) }
    }
    Note(stringResource(R.string.settings_transcription_note))
    if (isPickingLanguage) {
        BottomSheet(stringResource(R.string.settings_language_title), { isPickingLanguage = false }) {
            Column(Modifier.selectableGroup()) {
                SpokenLanguage.entries.forEach { language ->
                    RadioRow(
                        stringResource(language.label), stringResource(language.body),
                        isSelected = language == defaults.language,
                        inset = SheetPadding,
                        onSelect = afterSheet(first = { onDefaults { copy(language = language) } }) { isPickingLanguage = false },
                    )
                }
            }
        }
    }
}

private val AutoTranscription.label: Int
    @StringRes get() = when (this) {
        AutoTranscription.OFF -> R.string.settings_auto_off
        AutoTranscription.CHARGING -> R.string.settings_auto_charging
        AutoTranscription.ALWAYS -> R.string.settings_auto_always
    }

private val AutoTranscription.body: Int
    @StringRes get() = when (this) {
        AutoTranscription.OFF -> R.string.settings_auto_off_body
        AutoTranscription.CHARGING -> R.string.settings_auto_charging_body
        AutoTranscription.ALWAYS -> R.string.settings_auto_always_body
    }

private val SpokenLanguage.label: Int
    @StringRes get() = when (this) {
        SpokenLanguage.KOREAN -> R.string.settings_language_korean
        SpokenLanguage.ENGLISH -> R.string.settings_language_english
        SpokenLanguage.JAPANESE -> R.string.settings_language_japanese
        SpokenLanguage.CHINESE -> R.string.settings_language_chinese
        SpokenLanguage.AUTO -> R.string.settings_language_auto
    }

private val SpokenLanguage.body: Int
    @StringRes get() = when (this) {
        SpokenLanguage.KOREAN -> R.string.settings_language_checked
        SpokenLanguage.ENGLISH, SpokenLanguage.JAPANESE, SpokenLanguage.CHINESE -> R.string.settings_language_unchecked
        SpokenLanguage.AUTO -> R.string.settings_language_auto_body
    }
