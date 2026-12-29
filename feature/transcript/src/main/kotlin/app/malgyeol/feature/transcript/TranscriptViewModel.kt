package app.malgyeol.feature.transcript

import android.content.Context
import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.malgyeol.core.audio.recorder.Recorder
import app.malgyeol.core.audio.recorder.isBusy
import app.malgyeol.core.audio.waveform.WaveformStore
import app.malgyeol.core.common.ApplicationScope
import app.malgyeol.core.common.withoutMessage
import app.malgyeol.core.database.DictionaryRepository
import app.malgyeol.core.database.ProcessingRepository
import app.malgyeol.core.database.RecordingEditor
import app.malgyeol.core.database.RecordingRepository
import app.malgyeol.core.database.TranscriptEditor
import app.malgyeol.core.database.TranscriptRepository
import app.malgyeol.core.database.model.Folder
import app.malgyeol.core.database.model.LineChange
import app.malgyeol.core.database.model.LineSplit
import app.malgyeol.core.database.model.MarkerKind
import app.malgyeol.core.database.model.ProcessingStatus
import app.malgyeol.core.database.model.RecordingDetail
import app.malgyeol.core.database.model.SpeakerPick
import app.malgyeol.core.database.model.TextChange
import app.malgyeol.core.database.model.TranscriptEdit
import app.malgyeol.core.database.model.TranscriptVersion
import app.malgyeol.core.database.model.UndoResult
import app.malgyeol.core.database.model.reverting
import app.malgyeol.core.inference.ModelRole
import app.malgyeol.core.inference.TranscriptStyle
import app.malgyeol.core.inference.VerifiedModels
import app.malgyeol.core.processing.Processing
import app.malgyeol.core.processing.ProcessingSettings
import app.malgyeol.core.processing.StartChoice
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

internal enum class DoneKind { TEXT, TERMS, REVERTED, SPEAKER, SPLIT, RENAME, MERGE, UNMERGE }

/** 다른 화면에서 찾은 줄과 그때 찾던 말. */
data class FoundPlace(val lineId: Long, val query: String)

/** 여러 줄을 고르는 중. [speakerId] 가 있으면 그 화자의 줄만 보여 준다. */
internal data class LineSelection(val lineIds: Set<Long> = emptySet(), val speakerId: Long? = null)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel(assistedFactory = TranscriptViewModel.Factory::class)
class TranscriptViewModel @AssistedInject constructor(
    @Assisted private val recordingId: String,
    /** 있으면 이 줄에서 시작한다. */
    @Assisted found: FoundPlace?,
    private val savedState: SavedStateHandle,
    @ApplicationContext context: Context,
    private val repository: RecordingRepository,
    waveforms: WaveformStore,
    recorder: Recorder,
    models: VerifiedModels,
    statuses: ProcessingRepository,
    private val transcripts: TranscriptRepository,
    private val transcriptEditor: TranscriptEditor,
    private val processing: Processing,
    dictionary: DictionaryRepository,
    processingSettings: ProcessingSettings,
    val editor: RecordingEditor,
    @param:ApplicationScope private val appScope: CoroutineScope,
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(recordingId: String, found: FoundPlace?): TranscriptViewModel
    }

    val player = RecordingPlayer(context, recordingId, viewModelScope)

    val detail: StateFlow<DetailState> = repository.observeDetail(recordingId)
        .map { if (it == null) DetailState.Deleted else DetailState.Shown(it) }
        .whileVisible(DetailState.Loading)

    val folders: StateFlow<List<Folder>> = repository.observeFolders().whileVisible(emptyList())

    /** 새로 전사할 때 먼저 골라 두는 방식. */
    val defaultStyle: StateFlow<TranscriptStyle> =
        processingSettings.defaults.map { it.style }.whileVisible(TranscriptDefaults().style)

    /** 이 녹음을 전사할 때 쓸 단어의 수. */
    val wordCount: StateFlow<Int> =
        dictionary.observeListed(recordingId).map { it.size }.flowOn(Dispatchers.Default).whileVisible(0)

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

    /** 읽기 전이면 null. */
    val hasSpeakerModel: StateFlow<Boolean?> = models.observe(ModelRole.DIARIZATION).map { it != null }.whileVisible(null)

    /** 새로 전사하면 화자도 나누기로 해 두었다. */
    val wantsSpeakers: StateFlow<Boolean> = processingSettings.defaults.map { it.hasSpeakers }.whileVisible(false)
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

    /** 이 녹음을 열게 한 찾기. 여기서 새로 찾고 나면 없다. */
    private val found = MutableStateFlow(found)

    /** [found] 의 자리. 아직 읽지 못했거나 그 말이 이제 없으면 null. */
    internal val arrival: StateFlow<SearchMatch?> = combine(page, this.found) { page, found -> found?.let { page?.rows?.placeOf(it) } }
        .flowOn(Dispatchers.Default)
        .whileVisible(null)

    /** [arrival] 로 이미 데려갔다. 다른 화면을 열었다 돌아오거나 앱이 죽었다 살아나도 보던 자리에 둔다. */
    internal var hasArrived: Boolean
        get() = savedState[KEY_ARRIVED] ?: false
        set(value) = savedState.set(KEY_ARRIVED, value)

    /** null 이면 고르는 중이 아니다. */
    internal val selection = MutableStateFlow<LineSelection?>(null)
    internal val notice = MutableStateFlow<EditNotice?>(null)

    /** 화자를 나누면 고친 것이 지워진다고 알리고 답을 기다린다. */
    val isSeparatingAsked = MutableStateFlow(false)

    init {
        // 화면이 뒤에 있어도 지워진 녹음의 재생은 멈춘다.
        viewModelScope.launch { repository.observeDetail(recordingId).first { it == null }; player.stopIfLoaded() }
    }

    fun transcribe(choice: StartChoice) = processing.start(recordingId, choice)

    /** 글만 있는 녹음의 화자를 나눈다. 지워질 것이 있으면 먼저 묻는다. */
    fun separateSpeakers() = unlessEdited(::separateSpeakersAnyway)

    fun separateSpeakersAnyway() = processing.separateSpeakers(recordingId)

    fun resumeProcessing() = unlessEdited { processing.resume(recordingId) }

    /** 아직 끝나지 않았는데 고친 것이 있으면 화자만 나누던 것이고, 다 나누면 그것이 지워진다. */
    private fun unlessEdited(start: () -> Unit) {
        viewModelScope.launch {
            if (transcripts.observeEdits(recordingId).first().any { !it.isUndone }) isSeparatingAsked.value = true else start()
        }
    }

    fun stopProcessing() = processing.cancel(recordingId)

    /** 다른 화면에서 찾던 말이 있으면 그것부터 잇는다. */
    fun openSearch() {
        query.value = found.value?.query.orEmpty()
    }

    fun closeSearch() {
        query.value = null
        found.value = null
    }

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

    /** 받아 적을 때 단어로 바꾼 곳 가운데 [pick] 이 고른 것을 원래 들린 말로 적는다. */
    fun revertWords(pick: (LineChange) -> Boolean) {
        val changes = page.value?.lines?.reverting(pick) ?: return
        edit(DoneKind.REVERTED) { revertWords(changes, it) }
    }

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

    private companion object {
        const val KEY_ARRIVED = "arrived"
    }
}
