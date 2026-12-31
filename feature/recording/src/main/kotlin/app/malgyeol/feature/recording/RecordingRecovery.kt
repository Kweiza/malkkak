package app.malgyeol.feature.recording

import android.content.Context
import android.database.SQLException
import android.util.Log
import app.malgyeol.core.audio.PcmFormat
import app.malgyeol.core.audio.wav.RepairedWav
import app.malgyeol.core.audio.wav.WavRepair
import app.malgyeol.core.common.IoDispatcher
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.common.withoutMessage
import app.malgyeol.core.database.RecordingRepository
import app.malgyeol.core.database.model.NewRecording
import app.malgyeol.core.database.model.Recording
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/** 되살린 녹음. 화면이 한 번 알려 주고 [RecordingRecovery.acknowledge] 로 지운다. */
data class RecoveryReport(val count: Int, val totalMillis: Long)

/** 되살린 녹음이 생길 때마다 불린다. */
fun interface AfterRecovery {
    fun onRecovered()
}

/**
 * 앱이 죽으면서 끝맺지 못한 녹음을 되살린다. 프로세스가 뜰 때 [run] 을 한 번 부르고, 그 뒤로는 [watch] 가 지켜본다.
 *
 * 이미 녹음을 시작한 뒤에 돌아도 괜찮다. 이번 프로세스가 만든 행은 건드리지 않고, 파일 목록을 행보다
 * 먼저 읽으므로 그 사이 새로 생긴 녹음이 「행 없는 파일」로 보이지 않는다.
 */
@Singleton
class RecordingRecovery @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val repository: RecordingRepository,
    private val files: RecordingFiles,
    private val afterRecovery: AfterRecovery,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    private val _report = MutableStateFlow<RecoveryReport?>(null)
    val report: StateFlow<RecoveryReport?> = _report.asStateFlow()

    /** 저장공간이 꽉 차 DB 를 쓰지 못하면 그대로 두고 다음 실행에서 다시 한다. */
    suspend fun run() = orLater {
        repository.finishDeleting()
        recoverAll()
    }

    /** 끝맺지 못한 채 휴지통에 있던 녹음이 나오면 바로 되살린다. 끝나지 않는다. */
    suspend fun watch() = orLater {
        repository.observeUnfinished().distinctUntilChangedBy { rows -> rows.map { it.id } }.collect(::recoverRows)
    }

    private suspend fun orLater(work: suspend () -> Unit) = withContext(io) {
        try {
            work()
        } catch (e: SQLException) {
            Log.w(TAG, "지우던 것과 끝맺지 못한 녹음을 정리하지 못했다: ${e.withoutMessage()}")
        }
    }

    fun acknowledge() {
        _report.value = null
    }

    private suspend fun recoverAll() {
        val stored = files.storedIds()
        val known = repository.knownIds()
        recoverRows(repository.observeUnfinished().first())
        report((stored - known).mapNotNull { attempt(it, row = null) })
    }

    private suspend fun recoverRows(rows: List<Recording>) = report(rows.mapNotNull { attempt(it.id, row = it) })

    /** 아직 알리지 않은 것이 있으면 합쳐서 한 번에 알린다. */
    private fun report(recovered: List<Long>) {
        if (recovered.isEmpty()) return
        _report.update { RecoveryReport((it?.count ?: 0) + recovered.size, (it?.totalMillis ?: 0) + recovered.sum()) }
        afterRecovery.onRecovered()
    }

    /**
     * 되살린 길이를 돌려준다. 남길 것이 없어 지웠거나 실패했으면 null.
     *
     * 하나가 실패해도 나머지는 계속한다. 실패한 것은 그대로 남아 다음 실행에서 다시 시도된다.
     *
     * @param row null 이면 파일만 있고 DB 행을 잃은 녹음이다.
     */
    private suspend fun attempt(id: String, row: Recording?): Long? = try {
        recover(id, row)
    } catch (e: IOException) {
        keepForNextRun(id, e)
    } catch (e: SQLException) {
        keepForNextRun(id, e)
    }

    private fun keepForNextRun(id: String, cause: Exception): Long? {
        Log.w(TAG, "녹음을 되살리지 못했다: $id ${cause.withoutMessage()}")
        return null
    }

    private suspend fun recover(id: String, row: Recording?): Long? {
        val audio = files.audio(id)
        val lastWrittenAt = audio.lastModified()
        val expected = PcmFormat(row?.sampleRateHz ?: FALLBACK_RATE, row?.channels ?: 1)
        val repaired = if (audio.exists()) WavRepair.repair(audio, expected) else RepairedWav(expected, 0)
        val duration = repaired.format.framesToMillis(repaired.frames)
        if (row == null && repaired.frames > 0) register(id, repaired.format, startedAt = lastWrittenAt - duration)
        val isKept = repository.finishOrDiscard(id, repaired.frames, duration, audio.length(), isRecovered = true)
        return duration.takeIf { isKept }
    }

    /** 잃은 행을 다시 만든다. 시작한 때는 파일이 마지막으로 쓰인 때에서 거꾸로 셈한다. */
    private suspend fun register(id: String, format: PcmFormat, startedAt: Long) = repository.begin(
        NewRecording(
            id = id,
            title = context.defaultRecordingTitle(startedAt),
            createdAt = startedAt,
            folderId = null,
            sampleRateHz = format.sampleRateHz,
            channels = format.channels,
        ),
    )

    private companion object {
        const val TAG = "Recovery"
        const val FALLBACK_RATE = 48_000
    }
}
