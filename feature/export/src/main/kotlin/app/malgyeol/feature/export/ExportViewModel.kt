package app.malgyeol.feature.export

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.malgyeol.core.common.IoDispatcher
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.common.withoutMessage
import app.malgyeol.core.database.RecordingRepository
import app.malgyeol.core.database.model.RecordingState
import app.malgyeol.core.export.ExportDocument
import app.malgyeol.core.export.ExportOptions
import app.malgyeol.core.export.ExportSpeaker
import app.malgyeol.core.export.TextVersion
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

/** 같은 전사의 두 판. 어느 쪽을 고르든 글, 화자, 줄이 한 판에서만 나온다. */
data class ExportVersions(val original: ExportDocument, val edited: ExportDocument) {
    /** 고친 것이 하나라도 있어 두 판이 다르다. */
    val differ: Boolean = original.utterances != edited.utterances

    operator fun get(version: TextVersion): ExportDocument = when (version) {
        TextVersion.ORIGINAL -> original
        TextVersion.EDITED -> edited
    }
}

/** 녹음의 전사 결과를 내보낼 꼴로 준다. 결과가 없으면 null 이고, 그러면 화면은 소리만 내보낸다. */
fun interface TranscriptsForExport {
    fun observe(recordingId: String): Flow<ExportVersions?>
}

internal data class ExportState(
    val title: String,
    /** 파일이 없거나 아직 마무리하지 못한 녹음이면 null. */
    val audio: AudioToExport?,
    val transcript: ExportVersions?,
) {
    val hasText: Boolean get() = transcript != null && transcript.original.utterances.isNotEmpty()
    val hasSpeakers: Boolean get() = transcript != null && transcript.original.utterances.any { it.speaker != ExportSpeaker.NotSeparated }
    val hasEdits: Boolean get() = transcript?.differ == true
}

@HiltViewModel(assistedFactory = ExportViewModel.Factory::class)
internal class ExportViewModel @AssistedInject constructor(
    @Assisted private val recordingId: String,
    @param:ApplicationContext private val context: Context,
    repository: RecordingRepository,
    transcripts: TranscriptsForExport,
    private val files: RecordingFiles,
    private val writer: ExportWriter,
    private val saver: ExportSaver,
    @IoDispatcher io: CoroutineDispatcher,
) : ViewModel() {
    /** 녹음이 지워졌거나 아직 읽지 못했으면 null. */
    val state: StateFlow<ExportState?> = combine(
        repository.observeDetail(recordingId).map { it?.recording }.map { recording ->
            recording to recording?.takeIf { it.state == RecordingState.SAVED }?.let { files.audioToExport(recordingId) }
        }.flowOn(io),
        transcripts.observe(recordingId),
    ) { (recording, audio), transcript ->
        recording?.let { ExportState(it.title, audio, transcript) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _choice = MutableStateFlow<ExportChoice>(ExportChoice.Audio)
    val choice: StateFlow<ExportChoice> = _choice.asStateFlow()

    private val _version = MutableStateFlow(TextVersion.EDITED)
    val version: StateFlow<TextVersion> = _version.asStateFlow()

    private val _options = MutableStateFlow(ExportOptions())
    val options: StateFlow<ExportOptions> = _options.asStateFlow()

    private val isPreparingShare = MutableStateFlow(false)

    /** 쓰거나 공유할 것을 만드는 중. */
    val isWorking: StateFlow<Boolean> = combine(isPreparingShare, saver.state) { isSharing, save -> isSharing || save == SaveState.Working }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    private val _hasShareFailed = MutableStateFlow(false)
    val hasShareFailed: StateFlow<Boolean> = _hasShareFailed.asStateFlow()

    fun choose(choice: ExportChoice) {
        _choice.value = choice
    }

    fun choose(version: TextVersion) {
        _version.value = version
    }

    fun change(edit: (ExportOptions) -> ExportOptions) = _options.update(edit)

    fun acknowledgeShareFailure() {
        _hasShareFailed.value = false
    }

    /** 고른 것의 이름과 내용. 내보낼 수 없으면 null. */
    fun payload(): ExportPayload? {
        val state = state.value ?: return null
        val fallback = context.getString(R.string.export_untitled)
        return when (val choice = choice.value) {
            ExportChoice.Audio -> state.audio?.let {
                ExportPayload.Stored(exportFileName(state.title, it.extension, fallback), it.mimeType, it.file)
            }
            is ExportChoice.Text -> state.transcript?.takeIf { state.hasText }?.get(version.value)?.let {
                val (options, labels) = options.value to context.resources.exportLabels()
                ExportPayload.Written(exportFileName(state.title, choice.format.extension, fallback), choice.format.mimeType) {
                    it.render(choice.format, options, labels)
                }
            }
        }
    }

    /** @param payload 자리를 고르는 사이에 앱이 다시 떠서 무엇을 쓰려 했는지 잊었으면 null. */
    fun save(payload: ExportPayload?, target: Uri) = saver.save(payload, target)

    fun share(payload: ExportPayload, open: (Intent) -> Unit) {
        if (!isPreparingShare.compareAndSet(expect = false, update = true)) return
        viewModelScope.launch {
            try {
                open(writer.share(payload))
            } catch (e: IOException) {
                Log.w("Export", "공유할 것을 만들지 못했다: ${e.withoutMessage()}")
                _hasShareFailed.value = true
            } finally {
                isPreparingShare.value = false
            }
        }
    }

    @AssistedFactory
    interface Factory {
        fun create(recordingId: String): ExportViewModel
    }
}
