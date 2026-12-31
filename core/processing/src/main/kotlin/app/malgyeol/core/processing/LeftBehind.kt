package app.malgyeol.core.processing

import app.malgyeol.core.common.IoDispatcher
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.database.ProcessingRepository
import app.malgyeol.core.database.model.ProcessingStatus
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 돌리다 만 것을 무엇을 돌리기 전에 정리한다. 앱이 죽으면서 남긴 것이라 보통 프로세스마다 처음 한 번이면 된다.
 *
 * 저장공간이 꽉 차 정리하지 못했으면 다음에 부를 때 다시 한다. 처리기가 돌리던 것을 어떻게 됐는지 적지 못한 채
 * 그만두었을 때도([reopen]) 다시 한다. DB 에는 앱이 죽은 것과 똑같이 「돌고 있다」고 남아 있지만 앱이 죽은 횟수로는 세지 않는다.
 * 세면 시스템이 작업을 10분마다 멈추는 것만으로 저절로 하기를 그만두게 된다.
 */
@Singleton
class LeftBehind @Inject constructor(
    private val repository: ProcessingRepository,
    private val files: RecordingFiles,
    private val maker: SpeechAudioMaker,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    private val mutex = Mutex()
    @Volatile private var isSettled = false

    /** 앞선 프로세스가 남긴 것은 이미 정리했다. 이제 남는 것은 이 프로세스가 멈춘 것이다. */
    private var isOurs = false

    suspend fun settle() = withContext(io) {
        mutex.withLock {
            if (isSettled) return@withLock
            val now = System.currentTimeMillis()
            if (isOurs) repository.requeueStopped(now) else repository.requeueLeftBehind(now)
            isOurs = true
            // 바로 이어 갈 것이 아니면 처리하려고 만든 소리도 지운다. 한 시간에 230MB 이고 다시 만들 수 있다.
            val queued = repository.observeStatuses().first().filterValues { it is ProcessingStatus.Queued }.keys
            files.storedIds().filterNot(queued::contains).forEach { maker.discard(files.speech(it)) }
            isSettled = true
        }
    }

    /** 처리기가 엔진의 차례를 놓기 전에 부른다. 무엇이 돌고 있을 때 부르면 그것까지 줄 선 것으로 바뀐다. */
    fun reopen() {
        isSettled = false
    }
}
