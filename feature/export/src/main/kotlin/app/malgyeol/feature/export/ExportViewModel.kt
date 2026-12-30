package app.malgyeol.feature.export

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.malgyeol.core.common.IoDispatcher
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.common.withoutMessage
import app.malgyeol.core.database.RecordingRepository
import app.malgyeol.core.database.model.RecordingState
import app.malgyeol.core.export.exportFileName
import app.malgyeol.core.export.render
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 녹음의 전사 결과와 북마크, 메모를 내보낼 꼴로 준다. 끝까지 전사하지 않았으면 발화가 비어 있다. 녹음이 없으면 null. */
fun interface TranscriptsForExport {
    fun observe(recordingId: String): Flow<ExportVersions?>
}

@HiltViewModel(assistedFactory = ExportViewModel.Factory::class)
internal class ExportViewModel @AssistedInject constructor(
    @Assisted private val recordingId: String,
    private val savedState: SavedStateHandle,
    @param:ApplicationContext private val context: Context,
    repository: RecordingRepository,
    transcripts: TranscriptsForExport,
    private val files: RecordingFiles,
    private val writer: ExportWriter,
    private val saver: ExportSaver,
    @IoDispatcher io: CoroutineDispatcher,
) : ViewModel() {
    private val picks = MutableStateFlow(ExportPicks())

    /** 녹음이 지워졌거나 아직 읽지 못했으면 null. */
    val state: StateFlow<ExportState?> = combine(
        repository.observeDetail(recordingId).map { it?.recording }.map { recording ->
            recording to recording?.takeIf { it.state == RecordingState.SAVED }?.let { files.audioToExport(recordingId) }
        }.flowOn(io),
        transcripts.observe(recordingId),
        picks,
    ) { (recording, audio), versions, picks ->
        if (recording == null || versions == null) return@combine null
        val hasSound = recording.hasSound || recording.state != RecordingState.SAVED
        ExportState(ExportSource(recording.title, hasSound, audio, versions), picks)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val isPreparing = MutableStateFlow(false)

    /** 쓰거나 공유할 것을 만드는 중. */
    val isWorking: StateFlow<Boolean> = combine(isPreparing, saver.state) { isPreparing, save -> isPreparing || save == SaveState.Working }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    private val _hasPrepareFailed = MutableStateFlow(false)
    val hasPrepareFailed: StateFlow<Boolean> = _hasPrepareFailed.asStateFlow()

    private val _toSave = MutableStateFlow<ExportPayload.Stored?>(null)

    /** 저장할 것을 굳혔다. 화면이 이것을 보면 저장할 자리를 고르러 간다. */
    val toSave: StateFlow<ExportPayload.Stored?> = _toSave.asStateFlow()

    fun pick(change: (ExportPicks) -> ExportPicks) = picks.update(change)

    fun acknowledgePrepareFailure() {
        _hasPrepareFailed.value = false
    }

    /** 고른 것의 이름과 내용. 내보낼 수 없으면 null. */
    fun payload(): ExportPayload? {
        // 화면이 다시 그려지기 전에 눌러도 방금 고른 대로 내보낸다.
        val state = state.value?.let { ExportState(it.source, picks.value) }?.takeIf { it.canExport } ?: return null
        fun name(extension: String) = exportFileName(state.source.title, extension, fallback = context.getString(R.string.export_untitled))
        return when (val choice = state.choice) {
            ExportChoice.Audio -> state.source.audio?.let { ExportPayload.Stored(name(it.extension), it.mimeType, it.file) }
            is ExportChoice.Text -> {
                val labels = context.resources.exportLabels()
                ExportPayload.Written(name(choice.format.extension), choice.format.mimeType) {
                    state.source.versions[state.version].render(choice.format, state.options, labels)
                }
            }
        }
    }

    /**
     * 저장을 눌렀다. 자리를 고르는 사이에 전사가 끝나거나 화면을 돌리거나 앱이 꺼졌다 떠도 누른 때의 것을 쓰게, 먼저 굳힌다.
     * 돌아와서 다시 만들면 메모만 담는다고 보고 고른 파일에 전사한 글까지 들어갈 수 있다.
     */
    fun save() = prepare { _toSave.value = writer.store(it) }

    /** [payload] 를 저장할 자리를 고르러 간다. */
    fun onAsk(payload: ExportPayload.Stored) {
        savedState[ASKED] = AskedExport(payload, at = System.currentTimeMillis()).toBundle()
        _toSave.value = null
    }

    /** @param target 고르지 않고 돌아왔으면 null. */
    fun saveTo(target: Uri?) {
        val asked = savedState.get<Bundle>(ASKED)?.let(AskedExport::from) ?: return
        if (target == null) viewModelScope.launch { writer.forget(asked.payload) } else saver.save(asked, target)
    }

    fun share(open: (Intent) -> Unit) = prepare { open(writer.share(it)) }

    private fun prepare(then: suspend (ExportPayload) -> Unit) {
        val payload = payload() ?: return
        if (!isPreparing.compareAndSet(expect = false, update = true)) return
        viewModelScope.launch {
            try {
                then(payload)
            } catch (e: IOException) {
                Log.w("Export", "내보낼 것을 만들지 못했다: ${e.withoutMessage()}")
                _hasPrepareFailed.value = true
            } finally {
                isPreparing.value = false
            }
        }
    }

    @AssistedFactory
    interface Factory {
        fun create(recordingId: String): ExportViewModel
    }

    private companion object {
        const val ASKED = "asked"
    }
}
