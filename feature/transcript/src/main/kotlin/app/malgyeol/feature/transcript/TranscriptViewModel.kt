package app.malgyeol.feature.transcript

import android.content.Context
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.malgyeol.core.audio.recorder.Recorder
import app.malgyeol.core.audio.recorder.isBusy
import app.malgyeol.core.audio.waveform.WaveformStore
import app.malgyeol.core.database.ProcessingRepository
import app.malgyeol.core.database.RecordingEditor
import app.malgyeol.core.database.RecordingRepository
import app.malgyeol.core.database.TranscriptRepository
import app.malgyeol.core.database.model.Folder
import app.malgyeol.core.database.model.ProcessingStatus
import app.malgyeol.core.database.model.RecordingDetail
import app.malgyeol.core.database.model.Transcript
import app.malgyeol.core.database.model.TranscriptOptions
import app.malgyeol.core.inference.ModelRole
import app.malgyeol.core.inference.TranscriptStyle
import app.malgyeol.core.inference.VerifiedModels
import app.malgyeol.core.processing.Processing
import app.malgyeol.feature.transcript.playback.RecordingPlayer
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed interface DetailState {
    data object Loading : DetailState
    data object Deleted : DetailState
    data class Shown(val detail: RecordingDetail) : DetailState
}

@HiltViewModel(assistedFactory = TranscriptViewModel.Factory::class)
class TranscriptViewModel @AssistedInject constructor(
    @Assisted private val recordingId: String,
    @ApplicationContext context: Context,
    repository: RecordingRepository,
    waveforms: WaveformStore,
    recorder: Recorder,
    models: VerifiedModels,
    statuses: ProcessingRepository,
    transcripts: TranscriptRepository,
    private val processing: Processing,
    val editor: RecordingEditor,
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(recordingId: String): TranscriptViewModel
    }

    val player = RecordingPlayer(context, recordingId, viewModelScope)

    val detail: StateFlow<DetailState> = repository.observeDetail(recordingId)
        .map { if (it == null) DetailState.Deleted else DetailState.Shown(it) }
        .whileVisible(DetailState.Loading)

    val folders: StateFlow<List<Folder>> = repository.observeFolders().whileVisible(emptyList())

    /** 몇 시간짜리 녹음은 처음 한 번 읽는 데 몇 초 걸린다. 그동안은 null. */
    val waveform: StateFlow<FloatArray?> = flow {
        // 막 끝낸 녹음은 파일이 닫힌 뒤에 행이 바뀐다. 저장된 것을 보고 나서 읽는다.
        detail.first { it is DetailState.Shown }
        try {
            emit(waveforms.load(recordingId))
        } catch (e: IOException) {
            Log.w("Transcript", "파형을 만들지 못했다", e)
            emit(FloatArray(0))
        }
    }.whileVisible(null)

    val isRecorderBusy: StateFlow<Boolean> = recorder.state.map { it.isBusy }.whileVisible(false)

    /** 읽기 전이면 null. */
    val hasModel: StateFlow<Boolean?> = models.observe(ModelRole.TRANSCRIPTION).map { it != null }.whileVisible(null)
    val status: StateFlow<ProcessingStatus?> = statuses.observeStatus(recordingId).whileVisible(null)
    val transcript: StateFlow<Transcript?> = transcripts.observe(recordingId).whileVisible(null)

    init {
        // 화면이 뒤에 있어도 지워진 녹음의 재생은 멈춘다.
        viewModelScope.launch { repository.observeDetail(recordingId).first { it == null }; player.stopIfLoaded() }
    }

    fun transcribe(style: TranscriptStyle) = processing.start(recordingId, TranscriptOptions(style = style))

    fun resumeProcessing() = processing.resume(recordingId)

    fun stopProcessing() = processing.cancel(recordingId)

    override fun onCleared() = player.release()

    private fun <T> kotlinx.coroutines.flow.Flow<T>.whileVisible(initial: T) =
        stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), initial)
}
