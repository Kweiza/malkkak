package app.malgyeol.core.processing

import app.malgyeol.core.common.ApplicationScope
import app.malgyeol.core.common.IoDispatcher
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.database.ProcessingRepository
import app.malgyeol.core.database.model.ProcessingStatus
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first

/** 앞선 프로세스가 돌리다 만 것을 이 프로세스에서 처음 한 번, 무엇을 돌리기 전에 정리한다. */
@Singleton
class LeftBehind @Inject constructor(
    private val repository: ProcessingRepository,
    private val files: RecordingFiles,
    private val maker: SpeechAudioMaker,
    @ApplicationScope scope: CoroutineScope,
    @IoDispatcher io: CoroutineDispatcher,
) {
    private val settled = scope.async(io, CoroutineStart.LAZY) {
        repository.requeueLeftBehind(System.currentTimeMillis())
        // 바로 이어 갈 것이 아니면 처리하려고 만든 소리도 지운다. 한 시간에 230MB 이고 다시 만들 수 있다.
        val queued = repository.observeStatuses().first().filterValues { it is ProcessingStatus.Queued }.keys
        files.storedIds().filterNot(queued::contains).forEach { maker.discard(files.speech(it)) }
    }

    suspend fun settle() = settled.await()
}
