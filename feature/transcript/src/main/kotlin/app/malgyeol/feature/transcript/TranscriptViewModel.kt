package app.malgyeol.feature.transcript

import android.content.Context
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.malgyeol.core.audio.recorder.Recorder
import app.malgyeol.core.audio.recorder.isBusy
import app.malgyeol.core.audio.waveform.WaveformStore
import app.malgyeol.core.common.ApplicationScope
import app.malgyeol.core.common.withoutMessage
import app.malgyeol.core.database.ProcessingRepository
import app.malgyeol.core.database.RecordingEditor
import app.malgyeol.core.database.RecordingRepository
import app.malgyeol.core.database.TranscriptEditor
import app.malgyeol.core.database.TranscriptRepository
import app.malgyeol.core.database.model.Folder
import app.malgyeol.core.database.model.LineSplit
import app.malgyeol.core.database.model.MarkerKind
import app.malgyeol.core.database.model.ProcessingStatus
import app.malgyeol.core.database.model.RecordingDetail
import app.malgyeol.core.database.model.SpeakerPick
import app.malgyeol.core.database.model.TextChange
import app.malgyeol.core.database.model.TranscriptEdit
import app.malgyeol.core.database.model.TranscriptVersion
import app.malgyeol.core.database.model.UndoResult
import app.malgyeol.core.inference.ModelRole
import app.malgyeol.core.inference.TranscriptStyle
import app.malgyeol.core.inference.VerifiedModels
import app.malgyeol.core.processing.Processing
import app.malgyeol.core.processing.ProcessingSettings
import app.malgyeol.core.processing.TranscriptDefaults
import app.malgyeol.feature.transcript.playback.RecordingPlayer
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed interface DetailState {
    data object Loading : DetailState
    data object Deleted : DetailState
    data class Shown(val detail: RecordingDetail) : DetailState
}

/** 방금 한 고치기의 결과. 화면이 한 번 알리고 치운다. */
internal sealed interface EditNotice {
    /** 되돌리기 단추와 함께 알린다. */
    data class Done(val editId: Long, val kind: DoneKind) : EditNotice
    data class Undone(val result: UndoResult) : EditNotice
}

internal enum class DoneKind { TEXT, TERMS, SPEAKER, SPLIT, RENAME, MERGE, UNMERGE }

/** 여러 줄을 고르는 중. [speakerId] 가 있으면 그 화자의 줄만 보여 준다. */
internal data class LineSelection(val lineIds: Set<Long> = emptySet(), val speakerId: Long? = null)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel(assistedFactory = TranscriptViewModel.Factory::class)
class TranscriptViewModel @AssistedInject constructor(
    @Assisted private val recordingId: String,
    @ApplicationContext context: Context,
    private val repository: RecordingRepository,
    waveforms: WaveformStore,
    recorder: Recorder,
    models: VerifiedModels,
    statuses: ProcessingRepository,
    transcripts: TranscriptRepository,
    private val transcriptEditor: TranscriptEditor,
    private val processing: Processing,
    processingSettings: ProcessingSettings,
    val editor: RecordingEditor,
    @param:ApplicationScope private val appScope: CoroutineScope,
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

    /** 새로 전사할 때 먼저 골라 두는 방식. */
    val defaultStyle: StateFlow<TranscriptStyle> =
        processingSettings.defaults.map { it.style }.whileVisible(TranscriptDefaults().style)

    /** 몇 시간짜리 녹음은 처음 한 번 읽는 데 몇 초 걸린다. 그동안은 null. */
    val waveform: StateFlow<FloatArray?> = flow {
        // 막 끝낸 녹음은 파일이 닫힌 뒤에 행이 바뀐다. 저장된 것을 보고 나서 읽는다.
        detail.first { it is DetailState.Shown }
        try {
            emit(waveforms.load(recordingId))
        } catch (e: IOException) {
            Log.w("Transcript", "파형을 만들지 못했다: ${e.withoutMessage()}")
            emit(FloatArray(0))
        }
    }.whileVisible(null)

    val isRecorderBusy: StateFlow<Boolean> = recorder.state.map { it.isBusy }.whileVisible(false)

    /** 읽기 전이면 null. */
    val hasModel: StateFlow<Boolean?> = models.observe(ModelRole.TRANSCRIPTION).map { it != null }.whileVisible(null)
    val status: StateFlow<ProcessingStatus?> = statuses.observeStatus(recordingId).whileVisible(null)

    private val version = MutableStateFlow(TranscriptVersion.CORRECTED)
    internal val page: StateFlow<TranscriptPage?> = version
        .flatMapLatest { version -> transcripts.observe(recordingId, version).map { TranscriptPage(it, version) } }
        .flowOn(Dispatchers.Default)
        .whileVisible(null)
    val edits: StateFlow<List<TranscriptEdit>> = transcripts.observeEdits(recordingId).whileVisible(emptyList())

    /** null 이면 찾는 중이 아니다. */
    val query = MutableStateFlow<String?>(null)
    internal val matches: StateFlow<List<SearchMatch>> = combine(page, query) { page, query -> page?.rows?.search(query.orEmpty()).orEmpty() }
        .flowOn(Dispatchers.Default)
        .whileVisible(emptyList())

    /** null 이면 고르는 중이 아니다. */
    internal val selection = MutableStateFlow<LineSelection?>(null)
    internal val notice = MutableStateFlow<EditNotice?>(null)

    init {
        // 화면이 뒤에 있어도 지워진 녹음의 재생은 멈춘다.
        viewModelScope.launch { repository.observeDetail(recordingId).first { it == null }; player.stopIfLoaded() }
    }

    fun transcribe(style: TranscriptStyle) = processing.start(recordingId, style)

    fun resumeProcessing() = processing.resume(recordingId)

    fun stopProcessing() = processing.cancel(recordingId)

    fun show(version: TranscriptVersion) {
        this.version.value = version
    }

    fun addBookmark(positionMillis: Long) {
        appScope.launch { repository.addMarker(recordingId, positionMillis, MarkerKind.BOOKMARK, text = null, now = now()) }
    }

    // ---- 고치기. 화면이 먼저 닫혀도 끝까지 저장한다 ----

    /** null 이면 원문으로 되돌린다. */
    fun setText(lineId: Long, text: String?) = edit(DoneKind.TEXT) { setText(lineId, text, it) }

    fun replaceTerms(changes: List<TextChange>) = edit(DoneKind.TERMS) { replaceTerms(changes, it) }

    fun split(lineId: Long, at: LineSplit) = edit(DoneKind.SPLIT) { split(lineId, at, it) }

    fun setSpeaker(lineIds: Collection<Long>, pick: SpeakerPick) = edit(DoneKind.SPEAKER) { setSpeaker(lineIds, pick, it) }

    fun renameSpeaker(speakerId: Long, name: String) = edit(DoneKind.RENAME) { renameSpeaker(speakerId, name, it) }

    fun mergeSpeakers(from: Long, into: Long) = edit(DoneKind.MERGE) { mergeSpeakers(from, into, it) }

    fun unmergeSpeaker(speakerId: Long) = edit(DoneKind.UNMERGE) { unmergeSpeaker(speakerId, it) }

    private fun edit(kind: DoneKind, change: suspend TranscriptEditor.(now: Long) -> Long?) {
        appScope.launch { transcriptEditor.change(now())?.let { notice.value = EditNotice.Done(it, kind) } }
    }

    fun undo(editId: Long) {
        appScope.launch { notice.value = EditNotice.Undone(transcriptEditor.undo(editId, now())) }
    }

    override fun onCleared() = player.release()

    private fun now() = System.currentTimeMillis()

    private fun <T> Flow<T>.whileVisible(initial: T) =
        stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), initial)
}
