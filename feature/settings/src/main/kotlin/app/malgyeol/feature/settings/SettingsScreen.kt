package app.malgyeol.feature.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.malgyeol.core.audio.settings.CaptureSettings
import app.malgyeol.core.audio.settings.VoiceProcessing
import app.malgyeol.core.inference.ComputeDevice
import app.malgyeol.core.processing.ProcessingSettings
import app.malgyeol.core.processing.TRANSCRIPTION_DEVICES
import app.malgyeol.core.processing.USABLE_TRANSCRIPTION_DEVICES
import app.malgyeol.core.ui.BackButton
import app.malgyeol.core.ui.ChoiceRow
import app.malgyeol.core.ui.Note
import app.malgyeol.core.ui.Panel
import app.malgyeol.core.ui.ScreenPadding
import app.malgyeol.core.ui.SectionTitle
import app.malgyeol.core.ui.SwitchRow
import app.malgyeol.core.ui.TitleAndDescription
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** 앱 모듈만 아는 값. 화면은 이것으로 어느 판인지 보여 준다. */
data class AppEdition(val versionName: String, val canUseNetwork: Boolean)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val settings: CaptureSettings,
    private val processingSettings: ProcessingSettings,
    val edition: AppEdition,
) : ViewModel() {
    val processing: StateFlow<VoiceProcessing> = settings.preferences.map { it.processing }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), VoiceProcessing())

    /** 읽기 전이면 null. */
    val transcriptionDevice: StateFlow<ComputeDevice?> = processingSettings.transcriptionDevice
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun update(processing: VoiceProcessing) {
        viewModelScope.launch { settings.setProcessing(processing) }
    }

    fun transcribeOn(device: ComputeDevice) {
        viewModelScope.launch { processingSettings.setTranscriptionDevice(device) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsRoute(onClose: () -> Unit, onOpenModels: () -> Unit, viewModel: SettingsViewModel = hiltViewModel()) {
    val processing by viewModel.processing.collectAsStateWithLifecycle()
    val device by viewModel.transcriptionDevice.collectAsStateWithLifecycle()
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_title)) },
                navigationIcon = { BackButton(onClose) },
            )
        },
    ) { insets ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(insets)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = ScreenPadding)
                .padding(bottom = 24.dp),
        ) {
            SectionTitle(stringResource(R.string.settings_section_processing))
            Panel {
                SwitchRow(
                    stringResource(R.string.settings_noise_title), stringResource(R.string.settings_noise_body),
                    processing.noiseSuppression,
                ) { viewModel.update(processing.copy(noiseSuppression = it)) }
                SwitchRow(
                    stringResource(R.string.settings_gain_title), stringResource(R.string.settings_gain_body),
                    processing.automaticGain,
                ) { viewModel.update(processing.copy(automaticGain = it)) }
                SwitchRow(
                    stringResource(R.string.settings_echo_title), stringResource(R.string.settings_echo_body),
                    processing.echoCancellation,
                ) { viewModel.update(processing.copy(echoCancellation = it)) }
            }
            Note(stringResource(R.string.settings_processing_note))
            SectionTitle(stringResource(R.string.settings_section_models))
            Panel {
                TitleAndDescription(
                    stringResource(R.string.settings_models_title), stringResource(R.string.settings_models_body),
                    Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onOpenModels).padding(20.dp),
                )
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    TitleAndDescription(
                        stringResource(R.string.settings_device_title), stringResource(R.string.settings_device_body),
                    )
                    device?.let {
                        ChoiceRow(
                            TRANSCRIPTION_DEVICES, it, { device -> device.name }, viewModel::transcribeOn,
                            isEnabled = USABLE_TRANSCRIPTION_DEVICES::contains,
                        )
                    }
                }
            }
            SectionTitle(stringResource(R.string.settings_section_privacy))
            Panel {
                val isOnline = viewModel.edition.canUseNetwork
                TitleAndDescription(
                    stringResource(if (isOnline) R.string.settings_online_title else R.string.settings_offline_title),
                    stringResource(if (isOnline) R.string.settings_online_body else R.string.settings_offline_body),
                    Modifier.padding(20.dp),
                )
            }
            SectionTitle(stringResource(R.string.settings_section_about))
            Panel {
                TitleAndDescription(
                    stringResource(R.string.settings_version), viewModel.edition.versionName, Modifier.padding(20.dp),
                )
            }
        }
    }
}
