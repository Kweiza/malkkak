package app.malgyeol.feature.settings.advanced

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.malgyeol.core.common.EngineSupport
import app.malgyeol.core.common.IoDispatcher
import app.malgyeol.core.database.model.RunStage
import app.malgyeol.core.inference.ComputeDevice
import app.malgyeol.core.inference.ModelRole
import app.malgyeol.core.inference.NpuCheck
import app.malgyeol.core.inference.NpuChecks
import app.malgyeol.core.inference.VerifiedModel
import app.malgyeol.core.inference.VerifiedModels
import app.malgyeol.core.processing.ProcessingSettings
import app.malgyeol.core.processing.TRANSCRIPTION_DEVICES
import app.malgyeol.core.processing.Transcriber
import app.malgyeol.core.processing.measure.DeviceProbe
import app.malgyeol.core.processing.measure.EngineDiagnostics
import app.malgyeol.core.processing.measure.EngineMeasurement
import app.malgyeol.core.ui.ChoiceRow
import app.malgyeol.core.ui.LinkRow
import app.malgyeol.core.ui.Note
import app.malgyeol.core.ui.Panel
import app.malgyeol.core.ui.RecordOnlyPanel
import app.malgyeol.core.ui.SectionTitle
import app.malgyeol.core.ui.TitleAndDescription
import app.malgyeol.core.ui.sizeText
import app.malgyeol.feature.settings.R
import app.malgyeol.feature.settings.SettingsPage
import app.malgyeol.feature.settings.WideRow
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** 지금 이 순간의 기기. 메모리를 읽지 못했으면 null, 엔진이 꺼져 있으면 [engineMemory] 가 null. */
internal data class LiveValues(val appMemory: Long?, val engineMemory: Long?, val thermal: Int)

/** NPU 가 맞는 답을 내는지. 쓸 모델이 없으면 [check] 는 틀려서 못 쓰게 된 까닭이거나 null 이다. */
internal data class NpuFacts(val hasModel: Boolean, val check: NpuCheck?)

/** 단계 하나에서 쓰는 모델과 마지막으로 잰 값. 설치하지 않았거나 돌린 적이 없으면 null. */
internal data class StageFacts(val model: VerifiedModel?, val last: EngineMeasurement?)

@HiltViewModel
internal class DiagnosticsViewModel @Inject constructor(
    private val settings: ProcessingSettings,
    transcriber: Transcriber,
    private val diagnostics: EngineDiagnostics,
    private val models: VerifiedModels,
    npuChecks: NpuChecks,
    probe: DeviceProbe,
    @IoDispatcher io: CoroutineDispatcher,
    engines: EngineSupport,
) : ViewModel() {
    val canTranscribe: Boolean = engines.canTranscribe()

    /** 전사를 돌릴 곳과 고를 수 있는 곳. 읽기 전이면 null. */
    val devices: StateFlow<Pair<ComputeDevice, Set<ComputeDevice>>?> = combine(transcriber.device, transcriber.choices, ::Pair).shown()

    val live: StateFlow<LiveValues?> = flow {
        while (true) {
            emit(LiveValues(probe.appMemoryBytes(), probe.engineMemoryBytes(), probe.thermalStatus()))
            delay(LIVE_EVERY)
        }
    }.flowOn(io).shown()

    @OptIn(ExperimentalCoroutinesApi::class)
    val npu: StateFlow<NpuFacts?> =
        models.observe(ModelRole.NPU_ENCODER).flatMapLatest { model ->
            if (model != null) npuChecks.observe(model).map { NpuFacts(hasModel = true, it) }
            else npuChecks.latest.map { check -> NpuFacts(hasModel = false, check?.takeUnless(NpuCheck::isRight)) }
        }.shown()

    val transcription: StateFlow<StageFacts?> = facts(RunStage.TRANSCRIBE, ModelRole.TRANSCRIPTION)
    val diarization: StateFlow<StageFacts?> = facts(RunStage.DIARIZE, ModelRole.DIARIZATION)

    fun transcribeOn(device: ComputeDevice) {
        viewModelScope.launch { settings.setTranscriptionDevice(device) }
    }

    private fun facts(stage: RunStage, role: ModelRole) =
        combine(models.observe(role), diagnostics.observe(stage), ::StageFacts).shown()

    private fun <T> Flow<T>.shown(): StateFlow<T?> = stateIn(viewModelScope, SharingStarted.WhileSubscribed(), null)

    private companion object {
        val LIVE_EVERY = 2.seconds
    }
}

/** 고급 설정과 진단. 값은 엔진이 알려 준 것과 기기에서 잰 것뿐이다. */
@Composable
fun DiagnosticsRoute(onClose: () -> Unit, onBenchmark: () -> Unit) {
    val viewModel = hiltViewModel<DiagnosticsViewModel>()
    val devices by viewModel.devices.collectAsStateWithLifecycle()
    val live by viewModel.live.collectAsStateWithLifecycle()
    val npu by viewModel.npu.collectAsStateWithLifecycle()
    val transcription by viewModel.transcription.collectAsStateWithLifecycle()
    val diarization by viewModel.diarization.collectAsStateWithLifecycle()
    SettingsPage(stringResource(R.string.diag_title), onClose) {
        if (viewModel.canTranscribe) {
            SectionTitle(stringResource(R.string.settings_device_title))
            Panel {
                WideRow {
                    TitleAndDescription(stringResource(R.string.diag_device_choice), stringResource(R.string.settings_device_body))
                    devices?.let { (chosen, choices) ->
                        ChoiceRow(TRANSCRIPTION_DEVICES, chosen, { it.name }, viewModel::transcribeOn, isEnabled = choices::contains)
                    }
                }
            }
            SectionTitle(stringResource(R.string.diag_section_benchmark))
            Panel { LinkRow(stringResource(R.string.bench_title), stringResource(R.string.bench_body), onClick = onBenchmark) }
        } else {
            RecordOnlyPanel()
        }
        SelectionContainer {
            Column {
                live?.let { Live(it, npu) }
                Stage(stringResource(R.string.diag_section_transcription), transcription)
                Stage(stringResource(R.string.diag_section_diarization), diarization)
                Note(stringResource(R.string.diag_note))
            }
        }
    }
}

@Composable
private fun Live(live: LiveValues, npu: NpuFacts?) {
    val resources = LocalResources.current
    SectionTitle(stringResource(R.string.diag_section_now))
    Panel(Modifier) {
        Column(Modifier.padding(vertical = 12.dp)) {
            ValueRow(R.string.diag_app_memory, live.appMemory?.let(resources::sizeText))
            ValueRow(R.string.diag_engine_memory, live.engineMemory?.let(resources::sizeText) ?: stringResource(R.string.diag_engine_off))
            ValueRow(R.string.diag_thermal, thermalText(live.thermal))
            if (npu != null && (npu.hasModel || npu.check != null)) ValueRow(R.string.diag_npu_check, npuCheckText(npu.check))
        }
    }
}

@Composable
private fun npuCheckText(check: NpuCheck?): String = when (check?.isRight) {
    null -> stringResource(R.string.diag_npu_check_never)
    true -> stringResource(R.string.diag_npu_check_right, check.detail)
    false -> stringResource(R.string.diag_npu_check_wrong, check.detail)
}

@Composable
private fun Stage(title: String, facts: StageFacts?) {
    if (facts == null) return
    SectionTitle(title)
    val (model, last) = facts
    if (last != null) {
        Panel { Column(Modifier.padding(vertical = 12.dp)) { MeasurementRows(last) } }
        // 그 뒤로 모델을 바꿨으면 잰 값은 지금 모델의 것이 아니다.
        if (model != null && model.sha256 != last.modelSha256) Note(stringResource(R.string.diag_model_changed))
    } else {
        Note(stringResource(R.string.diag_never_ran))
    }
    if (model == null) {
        Note(stringResource(R.string.diag_no_model))
    } else if (model.sha256 != last?.modelSha256) {
        Panel { Column(Modifier.padding(vertical = 12.dp)) { ModelRows(model.id, model.precision, model.revision, model.sha256) } }
    }
}
