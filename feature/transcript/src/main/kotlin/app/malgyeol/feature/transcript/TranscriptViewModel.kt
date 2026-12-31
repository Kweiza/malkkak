package app.malgyeol.feature.transcript

import android.content.Context
import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.malgyeol.core.audio.recorder.Recorder
import app.malgyeol.core.audio.recorder.isBusy
import app.malgyeol.core.audio.waveform.WaveformStore
import app.malgyeol.core.common.EngineSupport
import app.malgyeol.core.common.text.tidy
import app.malgyeol.core.common.withoutMessage
import app.malgyeol.core.database.DictionaryRepository
import app.malgyeol.core.database.EditRunner
import app.malgyeol.core.database.ProcessingRepository
import app.malgyeol.core.database.RecordingEditor
import app.malgyeol.core.database.RecordingRepository
import app.malgyeol.core.database.TranscriptEditor
import app.malgyeol.core.database.TranscriptRepository
import app.malgyeol.core.database.model.Folder
import app.malgyeol.core.database.model.LineChange
import app.malgyeol.core.database.model.LineSplit
import app.malgyeol.core.database.model.MadeWith
import app.malgyeol.core.database.model.MarkerKind
import app.malgyeol.core.database.model.RecordingDetail
import app.malgyeol.core.database.model.SpeakerPick
import app.malgyeol.core.database.model.Term
import app.malgyeol.core.database.model.TextChange
import app.malgyeol.core.database.model.TranscriptEdit
import app.malgyeol.core.database.model.TranscriptVersion
import app.malgyeol.core.database.model.UndoResult
import app.malgyeol.core.database.model.reverting
import app.malgyeol.core.inference.ModelRole
import app.malgyeol.core.inference.VerifiedModels
import app.malgyeol.core.processing.Processing
import app.malgyeol.core.processing.ProcessingSettings
import app.malgyeol.core.processing.StartChoice
import app.malgyeol.core.processing.StartRefusal
import app.malgyeol.feature.transcript.dictionary.newlyFixed
import app.malgyeol.feature.transcript.playback.RecordingPlayer
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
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
    /**
     * 되돌리기 단추와 함께 알린다.
     *
     * @property draft 고친 말이 자주 쓰는 단어에 넣을 만하면 단어 창에 채울 것. 함께 권한다.
     */
    data class Done(val editId: Long, val kind: DoneKind, val draft: Term? = null) : EditNotice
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
    engines: EngineSupport,
    statuses: ProcessingRepository,
    private val transcripts: TranscriptRepository,
    private val transcriptEditor: TranscriptEditor,
    private val processing: Processing,
    private val dictionary: DictionaryRepository,
    processingSettings: ProcessingSettings,
    val editor: RecordingEditor,
    private val edits: EditRunner,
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

    /** 단어가 많으면 고르는 데 시간이 걸린다. 그동안 [setup] 이 기다리지 않게 0 이나 전에 센 것으로 둔다. */
    private val wordCount: StateFlow<Int> =
        dictionary.observeListed(recordingId).map { it.size }.flowOn(Dispatchers.Default).whileVisible(0)

    /** 읽기 전이면 null. */
    internal val setup: StateFlow<ProcessingSetup?> = combine(
        statuses.observeStatus(recordingId),
        models.observe(ModelRole.TRANSCRIPTION),
        models.observe(ModelRole.DIARIZATION),
        processingSettings.defaults,
        wordCount,
    ) { status, model, speakerModel, defaults, wordCount ->
        ProcessingSetup(status, engines.canTranscribe(), model != null, speakerModel != null, defaults.hasSpeakers, defaults.style, wordCount)
    }.whileVisible(null)

    /** 무엇으로 전사했는지. 저장한 결과가 없으면 비어 있다. */
    internal val madeWith: StateFlow<List<MadeWith>> = statuses.observeMadeWith(recordingId).whileVisible(emptyList())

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

    private val version = MutableStateFlow(TranscriptVersion.CORRECTED)
    internal val page: StateFlow<TranscriptPage?> = version
        .flatMapLatest { version -> transcripts.observe(recordingId, version).map { TranscriptPage(it, version) } }
        .flowOn(Dispatchers.Default)
        .whileVisible(null)
    val history: StateFlow<List<TranscriptEdit>> = transcripts.observeEdits(recordingId).whileVisible(emptyList())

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

    /** 지금 글을 지우지 않으려고 다시 전사하지 않은 까닭. 화면이 한 번 알리고 치운다. */
    val refusal = MutableStateFlow<StartRefusal?>(null)

    fun transcribe(choice: StartChoice) = processing.start(recordingId, choice) { refusal.value = it }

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
        edits.launch { repository.addMarker(recordingId, positionMillis, MarkerKind.BOOKMARK, text = null, now = now()) }
    }

    // ---- 고치기 ----

    /** 적었으면 true. */
    suspend fun setText(lineId: Long, text: String): Boolean {
        val line = page.value?.line(lineId)
        val folderId = (detail.value as? DetailState.Shown)?.detail?.recording?.folderId
        // 권하지 못해도 글은 남는다.
        suspend fun draft(): Term? = line?.let { edits.quietly { listOfNotNull(dictionary.draftOf(it.newlyFixed(text.tidy()), folderId)) } }?.firstOrNull()
        return save(DoneKind.TEXT, ::draft) { setText(lineId, text, it) }
    }

    fun restoreText(lineId: Long) = edit(DoneKind.TEXT) { setText(lineId, text = null, it) }

    fun replaceTerms(changes: List<TextChange>) = edit(DoneKind.TERMS) { replaceTerms(changes, it) }

    /** 받아 적을 때 단어로 바꾼 곳 가운데 [pick] 이 고른 것을 원래 들린 말로 적는다. */
    fun revertWords(pick: (LineChange) -> Boolean) {
        val changes = page.value?.lines?.reverting(pick) ?: return
        edit(DoneKind.REVERTED) { revertWords(changes, it) }
    }

    /** 적었으면 true. */
    suspend fun split(lineId: Long, at: LineSplit): Boolean = save(DoneKind.SPLIT) { split(lineId, at, it) }

    fun setSpeaker(lineIds: Collection<Long>, pick: SpeakerPick) = edit(DoneKind.SPEAKER) { setSpeaker(lineIds, pick, it) }

    /** 적었으면 true. */
    suspend fun renameSpeaker(speakerId: Long, name: String): Boolean = save(DoneKind.RENAME) { renameSpeaker(speakerId, name, it) }

    fun mergeSpeakers(from: Long, into: Long) = edit(DoneKind.MERGE) { mergeSpeakers(from, into, it) }

    fun unmergeSpeaker(speakerId: Long) = edit(DoneKind.UNMERGE) { unmergeSpeaker(speakerId, it) }

    /** 시키고 잊는다. */
    private fun edit(kind: DoneKind, change: suspend TranscriptEditor.(now: Long) -> Long?) = edits.launch { apply(kind, NO_DRAFT, change) }

    /** 쓰던 글이 있는 창은 적은 뒤에 닫으려고 기다린다. */
    private suspend fun save(
        kind: DoneKind,
        draft: suspend () -> Term? = NO_DRAFT,
        change: suspend TranscriptEditor.(now: Long) -> Long?,
    ): Boolean = edits.run { apply(kind, draft, change) } != null

    /** @param draft 다 적은 뒤에 함께 권할 단어를 찾는다. */
    private suspend fun apply(kind: DoneKind, draft: suspend () -> Term?, change: suspend TranscriptEditor.(now: Long) -> Long?) {
        transcriptEditor.change(now())?.let { notice.value = EditNotice.Done(it, kind, draft()) }
    }

    fun undo(editId: Long) {
        edits.launch { notice.value = EditNotice.Undone(transcriptEditor.undo(editId, now())) }
    }

    override fun onCleared() = player.release()

    private fun now() = System.currentTimeMillis()

    private fun <T> Flow<T>.whileVisible(initial: T) =
        stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), initial)

    private companion object {
        const val KEY_ARRIVED = "arrived"
        val NO_DRAFT: suspend () -> Term? = { null }
    }
}
