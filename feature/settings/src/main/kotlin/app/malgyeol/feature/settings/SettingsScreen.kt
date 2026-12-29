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
import app.malgyeol.core.inference.ModelRole
import app.malgyeol.core.inference.TranscriptStyle
import app.malgyeol.core.inference.VerifiedModels
import app.malgyeol.core.processing.AutoTranscription
import app.malgyeol.core.processing.ProcessingSettings
import app.malgyeol.core.processing.SpokenLanguage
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
import app.malgyeol.core.ui.SectionTitle
import app.malgyeol.core.ui.SheetPadding
import app.malgyeol.core.ui.SwitchRow
import app.malgyeol.core.ui.TitleAndDescription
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

/** @property hasModel 전사 모델이 설치되어 있는지. 없으면 저절로 전사하지 못한다. */
data class TranscriptionChoices(val auto: AutoTranscription, val defaults: TranscriptDefaults, val hasModel: Boolean)

/** 설정에서 여는 화면. */
enum class SettingsPlace { MODELS, STORAGE, LICENSES, DIAGNOSTICS }

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val settings: CaptureSettings,
    private val processingSettings: ProcessingSettings,
    models: VerifiedModels,
    val lock: AppLock,
    val edition: AppEdition,
) : ViewModel() {
    val processing: StateFlow<VoiceProcessing> = settings.preferences.map { it.processing }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), VoiceProcessing())

    /** 읽기 전이면 null. */
    val transcription: StateFlow<TranscriptionChoices?> = combine(
        processingSettings.autoTranscription, processingSettings.defaults, models.observe(ModelRole.TRANSCRIPTION).map { it != null },
        ::TranscriptionChoices,
    ).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun update(processing: VoiceProcessing) {
        viewModelScope.launch { settings.setProcessing(processing) }
    }

    fun update(auto: AutoTranscription) {
        viewModelScope.launch { processingSettings.setAutoTranscription(auto) }
    }

    fun update(defaults: TranscriptDefaults) {
        viewModelScope.launch { processingSettings.setDefaults(defaults) }
    }
}

@Composable
fun SettingsRoute(onClose: () -> Unit, onOpen: (SettingsPlace) -> Unit, viewModel: SettingsViewModel = hiltViewModel()) {
    val processing by viewModel.processing.collectAsStateWithLifecycle()
    val transcription by viewModel.transcription.collectAsStateWithLifecycle()
    SettingsPage(stringResource(R.string.settings_title), onClose) {
        SectionTitle(stringResource(R.string.settings_section_processing))
        Capture(processing, viewModel::update)
        SectionTitle(stringResource(R.string.settings_section_transcription))
        transcription?.let { Transcription(it, viewModel::update, viewModel::update, onOpenModels = { onOpen(SettingsPlace.MODELS) }) }
        SectionTitle(stringResource(R.string.settings_section_privacy))
        Panel {
            LockSwitch(viewModel.lock)
            PanelDivider()
            LinkRow(stringResource(R.string.settings_storage_title), stringResource(R.string.settings_storage_body)) {
                onOpen(SettingsPlace.STORAGE)
            }
            PanelDivider()
            val isOnline = viewModel.edition.canUseNetwork
            TitleAndDescription(
                stringResource(if (isOnline) R.string.settings_online_title else R.string.settings_offline_title),
                stringResource(if (isOnline) R.string.settings_online_body else R.string.settings_offline_body),
                Modifier.padding(PanelPadding),
            )
        }
        SectionTitle(stringResource(R.string.settings_section_about))
        Panel {
            TitleAndDescription(stringResource(R.string.settings_version), viewModel.edition.versionName, Modifier.padding(PanelPadding))
            PanelDivider()
            LinkRow(stringResource(R.string.licenses_title), stringResource(R.string.settings_licenses_body)) {
                onOpen(SettingsPlace.LICENSES)
            }
            PanelDivider()
            LinkRow(stringResource(R.string.diag_title), stringResource(R.string.settings_diag_body)) {
                onOpen(SettingsPlace.DIAGNOSTICS)
            }
        }
    }
}

@Composable
private fun Capture(processing: VoiceProcessing, onChange: (VoiceProcessing) -> Unit) {
    Panel {
        SwitchRow(
            stringResource(R.string.settings_noise_title), stringResource(R.string.settings_noise_body), processing.noiseSuppression,
        ) { onChange(processing.copy(noiseSuppression = it)) }
        PanelDivider()
        SwitchRow(
            stringResource(R.string.settings_gain_title), stringResource(R.string.settings_gain_body), processing.automaticGain,
        ) { onChange(processing.copy(automaticGain = it)) }
        PanelDivider()
        SwitchRow(
            stringResource(R.string.settings_echo_title), stringResource(R.string.settings_echo_body), processing.echoCancellation,
        ) { onChange(processing.copy(echoCancellation = it)) }
    }
    Note(stringResource(R.string.settings_processing_note))
}

@Composable
private fun Transcription(
    choices: TranscriptionChoices,
    onAuto: (AutoTranscription) -> Unit,
    onDefaults: (TranscriptDefaults) -> Unit,
    onOpenModels: () -> Unit,
) {
    val (auto, defaults, hasModel) = choices
    var isPickingLanguage by rememberSaveable { mutableStateOf(false) }
    Panel {
        LinkRow(stringResource(R.string.settings_models_title), stringResource(R.string.settings_models_body), onOpenModels)
        PanelDivider()
        WideRow {
            val body = if (hasModel) auto.body else R.string.settings_auto_no_model
            TitleAndDescription(stringResource(R.string.settings_auto_title), stringResource(body))
            ChoiceRow(AutoTranscription.entries, auto, { stringResource(it.label) }, onAuto)
        }
    }
    Note(stringResource(R.string.settings_auto_note))
    Panel {
        LinkRow(stringResource(R.string.settings_language_title), stringResource(defaults.language.label)) { isPickingLanguage = true }
        PanelDivider()
        WideRow {
            TitleAndDescription(stringResource(R.string.settings_style_title), stringResource(R.string.settings_style_body))
            ChoiceRow(TranscriptStyle.entries, defaults.style, { stringResource(it.label()) }, { onDefaults(defaults.copy(style = it)) })
        }
        PanelDivider()
        SwitchRow(
            stringResource(R.string.settings_speakers_title), stringResource(R.string.settings_speakers_body), defaults.hasSpeakers,
        ) { onDefaults(defaults.copy(hasSpeakers = it)) }
    }
    Note(stringResource(R.string.settings_transcription_note))
    if (isPickingLanguage) {
        BottomSheet(stringResource(R.string.settings_language_title), { isPickingLanguage = false }) {
            Column(Modifier.selectableGroup()) {
                SpokenLanguage.entries.forEach { language ->
                    RadioRow(
                        stringResource(language.label), stringResource(language.body),
                        isSelected = language == defaults.language, inset = SheetPadding,
                    ) {
                        onDefaults(defaults.copy(language = language))
                        isPickingLanguage = false
                    }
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
