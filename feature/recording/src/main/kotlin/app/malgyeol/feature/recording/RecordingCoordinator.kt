package app.malgyeol.feature.recording

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.database.SQLException
import android.util.Log
import app.malgyeol.core.audio.capture.AudioRecordSource
import app.malgyeol.core.audio.capture.AudioRecordSourceFactory
import app.malgyeol.core.audio.capture.CaptureEngine
import app.malgyeol.core.audio.capture.CaptureGap
import app.malgyeol.core.audio.capture.CaptureMeter
import app.malgyeol.core.audio.capture.GapReason
import app.malgyeol.core.audio.capture.PcmSourceException
import app.malgyeol.core.audio.capture.StopReason
import app.malgyeol.core.audio.capture.StoragePolicy
import app.malgyeol.core.audio.capture.StorageProbe
import app.malgyeol.core.audio.device.Microphone
import app.malgyeol.core.audio.device.MicrophoneCatalog
import app.malgyeol.core.audio.device.choice
import app.malgyeol.core.audio.device.resolve
import app.malgyeol.core.audio.recorder.Recorder
import app.malgyeol.core.audio.recorder.RecorderState
import app.malgyeol.core.audio.recorder.RecorderState.Outcome
import app.malgyeol.core.audio.recorder.StartFailure
import app.malgyeol.core.audio.settings.CaptureSettings
import app.malgyeol.core.audio.wav.WavWriter
import app.malgyeol.core.common.ApplicationScope
import app.malgyeol.core.common.IoDispatcher
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.common.withoutMessage
import app.malgyeol.core.database.EditRunner
import app.malgyeol.core.database.RecordingRepository
import app.malgyeol.core.database.model.Gap
import app.malgyeol.core.database.model.GapKind
import app.malgyeol.core.database.model.MarkerKind
import app.malgyeol.core.database.model.NewRecording
import app.malgyeol.core.processing.Processing
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 녹음 하나의 처음과 끝을 맡는다: DB 행, 파일, 마이크, 상태.
 *
 * 순서가 중요하다. 행을 먼저 넣고 파일을 만든 다음 마이크를 연다. 어디서 죽더라도 [RecordingRecovery]
 * 가 행이나 파일 중 남은 것으로 녹음을 되살린다. 끝낼 때는 거꾸로 파일을 닫은 뒤에 행을 고친다.
 */
@Singleton
class RecordingCoordinator @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val repository: RecordingRepository,
    private val edits: EditRunner,
    private val files: RecordingFiles,
    private val sources: AudioRecordSourceFactory,
    private val microphones: MicrophoneCatalog,
    private val settings: CaptureSettings,
    private val storage: StorageProbe,
    private val processing: Processing,
    @param:ApplicationScope private val scope: CoroutineScope,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) : Recorder {
    /** @property scope 이 녹음이 도는 동안만 사는 일. */
    private class Session(val id: String, val scope: CoroutineScope, val notes: NoteWriter) {
        lateinit var engine: CaptureEngine

        @Volatile var source: AudioRecordSource? = null
        @Volatile var microphone: Microphone? = null
        @Volatile var draft: Memo? = null
    }

    private class Memo(val text: String, val positionMillis: Long)

    private val lifecycle = Mutex()

    @Volatile private var session: Session? = null

    private val _state = MutableStateFlow<RecorderState>(RecorderState.Idle())
    override val state: StateFlow<RecorderState> = _state.asStateFlow()

    private val _meter = MutableStateFlow(CaptureMeter.EMPTY)
    override val meter: StateFlow<CaptureMeter> = _meter.asStateFlow()

    override fun start(folderId: Long?) {
        if (!_state.compareAndSetIdle(RecorderState.Starting)) return
        // 권한 없이 서비스를 띄우면 포그라운드에 오르지 못해 앱이 죽는다. 먼저 본다.
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return fail(StartFailure.NOT_ALLOWED)
        }
        try {
            RecordingService.start(context, folderId)
        } catch (e: IllegalStateException) {
            // 앱이 화면에 없을 때 부르면 시스템이 서비스를 막는다.
            fail(StartFailure.NOT_ALLOWED, e)
        }
    }

    /** 서비스가 포그라운드에 올라간 뒤 부른다. */
    internal fun begin(folderId: Long?) {
        scope.launch(io) { lifecycle.withLock { if (session == null) open(folderId) } }
    }

    /** 서비스가 포그라운드에 오르지 못했다. 마이크 권한을 거둔 경우가 대부분이다. */
    internal fun rejectStart(cause: Exception) = fail(StartFailure.NOT_ALLOWED, cause)

    override fun pause() { session?.engine?.pause() }

    override fun resume() { session?.engine?.resume() }

    override fun stop() = stop(StopReason.USER)

    override fun selectMicrophone(microphone: Microphone) {
        val current = session ?: return
        apply(current, microphone)
        scope.launch { settings.setMicrophone(microphone.choice) }
    }

    override fun addBookmark() {
        val current = session ?: return
        addMarker(current, current.engine.positionMillis, MarkerKind.BOOKMARK, null)
    }

    override fun addMemo(text: String, positionMillis: Long) {
        val current = session ?: return
        current.draft = null
        addMemo(current, Memo(text, positionMillis))
    }

    override fun draftMemo(text: String, positionMillis: Long) {
        session?.draft = Memo(text, positionMillis)
    }

    override fun acknowledge() {
        _state.update { if (it is RecorderState.Idle) RecorderState.Idle() else it }
    }

    // ---- 시작 ----

    private suspend fun open(folderId: Long?) {
        val preferences = settings.preferences.first()
        val microphone = microphones.current().resolve(preferences.microphone)
        val format = sources.chooseFormat(microphone)
        if (!StoragePolicy(format).canStart(storage.availableBytes())) return fail(StartFailure.STORAGE_FULL)

        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val title = context.defaultRecordingTitle(now)
        val opened = Session(id, scope + SupervisorJob(scope.coroutineContext[Job]), NoteWriter(scope + io))
        opened.microphone = microphone
        var writer: WavWriter? = null
        try {
            repository.begin(NewRecording(id, title, now, folderId, format.sampleRateHz, format.channels))
            files.directory(id).mkdirs()
            writer = WavWriter.create(files.audio(id), format)
            opened.engine = CaptureEngine(
                openSource = {
                    sources.open(format, preferences.processing, opened.microphone) { silenced ->
                        opened.engine.setSilencedBySystem(silenced)
                    }.also { opened.source = it }
                },
                writer = writer,
                storage = storage,
                listener = listenerFor(opened),
            )
            opened.engine.start()
        } catch (e: PcmSourceException) {
            discard(opened, writer)
            return fail(StartFailure.MICROPHONE_UNAVAILABLE, e)
        } catch (e: IOException) {
            discard(opened, writer)
            return fail(StartFailure.STORAGE_FULL, e)
        } catch (e: SQLException) {
            discard(opened, writer)
            return fail(StartFailure.STORAGE_FULL, e)
        }

        session = opened
        _state.value = RecorderState.Active(id, title, opened.engine.status.value, microphone)
        opened.scope.launch { opened.engine.status.collect { status -> updateActive { it.copy(status = status) } } }
        opened.scope.launch { opened.engine.meter.collect { _meter.value = it } }
        opened.scope.launch { microphones.microphones.collect { followMicrophones(opened, it) } }
        opened.scope.launch { repository.awaitRemoved(id); stop(StopReason.USER) } // 녹음하는 중에 지웠다.
        opened.notes.write { repository.setInput(id, microphone?.name, opened.source?.profile.toString()) }
    }

    /** 시작하지 못한 녹음의 흔적을 지운다. 표본은 아직 하나도 없다. */
    private suspend fun discard(opened: Session, writer: WavWriter?) {
        opened.scope.cancel()
        writer?.close()
        try {
            repository.delete(opened.id)
        } catch (e: SQLException) {
            Log.w(TAG, "빈 녹음을 지우지 못했다. 다음 실행의 복구가 지운다: ${e.withoutMessage()}")
        }
    }

    private fun listenerFor(opened: Session) = object : CaptureEngine.Listener {
        override fun onGap(gap: CaptureGap) {
            opened.notes.write { repository.addGap(opened.id, Gap(gap.positionMillis, gap.lostMillis, gap.reason.toKind())) }
        }

        override fun onMustStop(reason: StopReason) = stop(reason)
    }

    private fun fail(failure: StartFailure, cause: Exception? = null) {
        Log.w(TAG, "녹음을 시작하지 못했다: $failure ${cause?.withoutMessage().orEmpty()}")
        _state.value = RecorderState.Idle(Outcome.NotStarted(failure))
    }

    // ---- 도는 동안 ----

    /** 쓰던 마이크가 빠지면 내장 마이크로 옮긴다. 녹음은 끊지 않는다. */
    private fun followMicrophones(current: Session, available: List<Microphone>) {
        val using = current.microphone
        if (using == null || available.any { it.deviceId == using.deviceId }) return
        available.resolve(using.choice)?.let { apply(current, it) }
    }

    private fun apply(current: Session, microphone: Microphone) {
        current.microphone = microphone
        current.source?.select(microphone)
        updateActive { it.copy(microphone = microphone) }
    }

    private fun addMemo(current: Session, memo: Memo) {
        if (memo.text.isNotBlank()) addMarker(current, memo.positionMillis, MarkerKind.MEMO, memo.text.trim())
    }

    /** 사용자가 남긴 것이다. 적지 못하면 다른 고치기처럼 알린다. */
    private fun addMarker(current: Session, positionMillis: Long, kind: MarkerKind, text: String?) {
        val now = System.currentTimeMillis()
        current.notes.write { edits.run { repository.addMarker(current.id, positionMillis, kind, text, now) } }
    }

    private inline fun updateActive(change: (RecorderState.Active) -> RecorderState.Active) =
        _state.update { if (it is RecorderState.Active) change(it) else it }

    // ---- 끝 ----

    private fun stop(reason: StopReason) {
        updateActive { it.copy(isStopping = true) }
        scope.launch(io) { lifecycle.withLock { session?.let { close(it, reason) } } }
    }

    private suspend fun close(current: Session, reason: StopReason) {
        // 쓰다 만 메모도 남긴다. 소리를 끝맺지 못해 복구에 맡길 때도 적혀 있도록 먼저 한다.
        current.draft?.let { addMemo(current, it) }
        var hasSound = false
        val outcome = try {
            val result = current.engine.stop(reason)
            hasSound = result.frames > 0
            // 끝내기 직전에 적은 메모까지 보고 남길지 정한다.
            current.notes.settle()
            val isKept = repository.finishOrDiscard(current.id, result.frames, result.durationMillis, files.audio(current.id).length())
            if (isKept) Outcome.Saved(current.id, result.reason) else Outcome.Empty
        } catch (e: IOException) {
            leaveToRecovery(current, e)
        } catch (e: SQLException) {
            leaveToRecovery(current, e)
        }
        current.scope.cancel()
        session = null
        _meter.value = CaptureMeter.EMPTY
        _state.value = RecorderState.Idle(outcome)
        // 녹음 서비스가 내려가기 전에 부른다. 앱이 뒤에 있어도 처리 서비스를 시작할 수 있는 때는 지금뿐이다.
        if (outcome is Outcome.Saved && outcome.reason != StopReason.WRITE_FAILED && hasSound) processing.onRecorded(outcome.recordingId)
    }

    /** 받은 표본은 디스크에 있다. 행이 「녹음 중」으로 남아 다음 실행의 복구가 마무리한다. */
    private fun leaveToRecovery(current: Session, cause: Exception): Outcome {
        Log.w(TAG, "녹음을 마무리하지 못했다: ${cause.withoutMessage()}")
        return Outcome.Saved(current.id, StopReason.WRITE_FAILED)
    }

    private companion object {
        const val TAG = "Recording"
    }
}

private fun MutableStateFlow<RecorderState>.compareAndSetIdle(next: RecorderState): Boolean {
    val current = value
    return current is RecorderState.Idle && compareAndSet(current, next)
}

private fun GapReason.toKind(): GapKind = when (this) {
    GapReason.USER_PAUSE -> GapKind.USER_PAUSE
    GapReason.SILENCED_BY_SYSTEM -> GapKind.SILENCED_BY_SYSTEM
    GapReason.DEVICE_LOST -> GapKind.DEVICE_LOST
    GapReason.OVERRUN -> GapKind.OVERRUN
}
