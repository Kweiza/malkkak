package app.malgyeol.feature.settings.advanced

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.malgyeol.core.common.IoDispatcher
import app.malgyeol.core.common.withoutMessage
import app.malgyeol.core.database.RecordingRepository
import app.malgyeol.core.database.model.Recording
import app.malgyeol.core.database.model.RecordingQuery
import app.malgyeol.core.database.model.RecordingState
import app.malgyeol.core.database.model.RunStage
import app.malgyeol.core.inference.EngineException
import app.malgyeol.core.processing.measure.Benchmark
import app.malgyeol.core.processing.measure.BenchmarkAudio
import app.malgyeol.core.processing.measure.BenchmarkException
import app.malgyeol.core.processing.measure.BenchmarkProblem
import app.malgyeol.core.processing.measure.BenchmarkReport
import app.malgyeol.core.ui.ActionRow
import app.malgyeol.core.ui.BottomSheet
import app.malgyeol.core.ui.Note
import app.malgyeol.core.ui.NoticeDialog
import app.malgyeol.core.ui.Panel
import app.malgyeol.core.ui.PanelDivider
import app.malgyeol.core.ui.RadioRow
import app.malgyeol.core.ui.SectionTitle
import app.malgyeol.core.ui.TitleAndDescription
import app.malgyeol.core.ui.durationText
import app.malgyeol.feature.settings.R
import app.malgyeol.feature.settings.SettingsPage
import app.malgyeol.feature.settings.WideRow
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal sealed interface BenchmarkState {
    data object Idle : BenchmarkState
    data class Running(val stage: RunStage, val progress: Float) : BenchmarkState
    data class Done(val report: BenchmarkReport) : BenchmarkState

    /** [problem] 이 null 이면 엔진이나 파일이 말썽이었다. */
    data class Failed(val problem: BenchmarkProblem?) : BenchmarkState
}

@HiltViewModel
internal class BenchmarkViewModel @Inject constructor(
    private val benchmark: Benchmark,
    recordings: RecordingRepository,
    @param:ApplicationContext private val context: Context,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) : ViewModel() {
    private val _state = MutableStateFlow<BenchmarkState>(BenchmarkState.Idle)
    val state: StateFlow<BenchmarkState> = _state.asStateFlow()

    val recordings: StateFlow<List<Recording>> = recordings.observe(RecordingQuery())
        .map { all -> all.filter { it.state == RecordingState.SAVED && it.durationMillis > 0 } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _hasSaveFailed = MutableStateFlow(false)
    val hasSaveFailed: StateFlow<Boolean> = _hasSaveFailed.asStateFlow()
    private var running: Job? = null

    fun start(audio: BenchmarkAudio) {
        val previous = running
        if (previous?.isActive == true) return
        running = viewModelScope.launch {
            _state.value = BenchmarkState.Running(RunStage.TRANSCRIBE, 0f)
            // 그만두라고 해도 엔진은 하던 계산을 마저 접고서야 비켜난다.
            previous?.join()
            _state.value = try {
                BenchmarkState.Done(benchmark.run(audio) { stage, progress -> _state.value = BenchmarkState.Running(stage, progress) })
            } catch (e: BenchmarkException) {
                BenchmarkState.Failed(e.problem)
            } catch (e: EngineException) {
                Log.w("Benchmark", "엔진이 재지 못했다: ${e.withoutMessage()}")
                BenchmarkState.Failed(null)
            } catch (e: IOException) {
                Log.w("Benchmark", "소리를 읽지 못했다: ${e.withoutMessage()}")
                BenchmarkState.Failed(null)
            }
        }
    }

    fun stop() {
        if (running?.isActive != true) return
        running?.cancel()
        _state.value = BenchmarkState.Idle
    }

    fun acknowledge() {
        _state.value = BenchmarkState.Idle
    }

    fun save(report: BenchmarkReport, target: Uri) {
        viewModelScope.launch {
            try {
                withContext(io) {
                    val output = context.contentResolver.openOutputStream(target, "wt") ?: throw IOException("파일을 열어 주지 않는다")
                    output.use { it.write(report.toJson().encodeToByteArray()) }
                }
            } catch (e: IOException) {
                saveFailed(e)
            } catch (e: SecurityException) {
                saveFailed(e)
            }
        }
    }

    fun acknowledgeSaveFailure() {
        _hasSaveFailed.value = false
    }

    private fun saveFailed(cause: Exception) {
        Log.w("Benchmark", "결과를 저장하지 못했다: ${cause.withoutMessage()}")
        _hasSaveFailed.value = true
    }
}

/** 화면을 보고 있는 동안만 잰다. 뒤로 가면 시스템이 앱을 늦춰 잰 값을 믿을 수 없다. */
@Composable
fun BenchmarkRoute(onClose: () -> Unit) {
    val viewModel = hiltViewModel<BenchmarkViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val recordings by viewModel.recordings.collectAsStateWithLifecycle()
    val hasSaveFailed by viewModel.hasSaveFailed.collectAsStateWithLifecycle()
    var chosenId by rememberSaveable { mutableStateOf<String?>(null) }
    var isPicking by rememberSaveable { mutableStateOf(false) }
    val chosen = recordings.firstOrNull { it.id == chosenId }
    val isRunning = state is BenchmarkState.Running
    val activity = LocalActivity.current
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { if (activity?.isChangingConfigurations != true) viewModel.stop() }
    if (isRunning) KeepScreenOn()

    SettingsPage(stringResource(R.string.bench_title), onClose) {
        SectionTitle(stringResource(R.string.bench_section_audio))
        Panel(Modifier.selectableGroup()) {
            RadioRow(
                stringResource(R.string.bench_sample), stringResource(R.string.bench_sample_body),
                isSelected = chosen == null, isEnabled = !isRunning,
            ) { chosenId = null }
            PanelDivider()
            RadioRow(
                chosen?.title ?: stringResource(R.string.bench_recording),
                chosen?.let { durationText(it.durationMillis) } ?: stringResource(R.string.bench_recording_body),
                isSelected = chosen != null, isEnabled = !isRunning && recordings.isNotEmpty(),
            ) { isPicking = true }
        }
        Note(stringResource(R.string.bench_note))
        Control(state, onStart = { viewModel.start(chosen?.let { BenchmarkAudio.Recording(it.id) } ?: BenchmarkAudio.Sample) }, viewModel::stop)
        (state as? BenchmarkState.Done)?.let { Report(it.report, viewModel::save) }
    }

    if (isPicking) {
        BottomSheet(stringResource(R.string.bench_recording), { isPicking = false }) {
            recordings.forEach { ActionRow(it.title, { chosenId = it.id; isPicking = false }, durationText(it.durationMillis)) }
        }
    }
    (state as? BenchmarkState.Failed)?.let {
        NoticeDialog(stringResource(R.string.bench_failed), stringResource(it.problem.message()), viewModel::acknowledge)
    }
    if (hasSaveFailed) {
        NoticeDialog(
            stringResource(R.string.bench_save_failed), stringResource(R.string.bench_save_failed_body), viewModel::acknowledgeSaveFailure,
        )
    }
}

@Composable
private fun Control(state: BenchmarkState, onStart: () -> Unit, onStop: () -> Unit) {
    val wide = Modifier.fillMaxWidth().heightIn(min = 52.dp)
    if (state !is BenchmarkState.Running) {
        Button(onStart, wide) { Text(stringResource(R.string.bench_start)) }
        return
    }
    Panel {
        WideRow {
            TitleAndDescription(
                stringResource(if (state.stage == RunStage.TRANSCRIBE) R.string.bench_transcribing else R.string.bench_diarizing),
                stringResource(R.string.bench_stay),
            )
            val bar = Modifier.fillMaxWidth()
            // 첫 조각이 끝나기 전에는 얼마나 왔는지 모른다.
            if (state.progress == 0f) LinearProgressIndicator(bar) else LinearProgressIndicator({ state.progress }, bar)
            TextButton(onStop, Modifier.fillMaxWidth()) { Text(stringResource(R.string.bench_stop)) }
        }
    }
}

@Composable
private fun Report(report: BenchmarkReport, onSave: (BenchmarkReport, Uri) -> Unit) {
    val picker = rememberLauncherForActivityResult(CreateDocument("application/json")) { it?.let { target -> onSave(report, target) } }
    SelectionContainer {
        Column {
            SectionTitle(stringResource(R.string.bench_section_transcription))
            Panel {
                Column(Modifier.padding(vertical = 12.dp)) {
                    // 정답이 없는 소리에는 오류율 줄 자체를 두지 않는다.
                    report.characterErrors?.let {
                        ValueRow(R.string.bench_cer, stringResource(R.string.bench_cer_value, it.rate * 100, it.errors, it.referenceLength))
                    }
                    MeasurementRows(report.transcription)
                }
            }
            SectionTitle(stringResource(R.string.bench_section_diarization))
            report.diarization?.let { Panel { Column(Modifier.padding(vertical = 12.dp)) { MeasurementRows(it) } } }
                ?: Note(stringResource(R.string.diag_no_model))
            Note(stringResource(if (report.characterErrors == null) R.string.bench_no_reference else R.string.bench_no_der))
        }
    }
    Button({ picker.launch(FILE_NAME) }, Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text(stringResource(R.string.bench_save)) }
}

@Composable
private fun KeepScreenOn() {
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
}

private fun BenchmarkProblem?.message(): Int = when (this) {
    BenchmarkProblem.BUSY -> R.string.bench_problem_busy
    BenchmarkProblem.RECORDING -> R.string.bench_problem_recording
    BenchmarkProblem.HEAT -> R.string.bench_problem_heat
    BenchmarkProblem.BATTERY -> R.string.bench_problem_battery
    BenchmarkProblem.MODEL_MISSING -> R.string.bench_problem_model
    null -> R.string.bench_problem_other
}

private const val FILE_NAME = "malgyeol-benchmark.json"
