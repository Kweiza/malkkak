package app.malgyeol.core.processing

import android.app.ForegroundServiceStartNotAllowedException
import android.content.Context
import android.util.Log
import app.malgyeol.core.common.ApplicationScope
import app.malgyeol.core.common.withoutMessage
import app.malgyeol.core.database.ProcessingRepository
import app.malgyeol.core.database.model.TranscriptOptions
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

/** 화면이 처리를 시키는 자리. 줄을 세우고 서비스를 깨울 뿐, 돌리는 것은 [ProcessingService] 다. */
@Singleton
class Processing @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val repository: ProcessingRepository,
    @param:ApplicationScope private val scope: CoroutineScope,
) {
    /** 이 프로세스에서 처음 한 번, 무엇을 돌리기 전에 앞선 프로세스가 남긴 것을 정리한다. */
    private val leftBehind = scope.async(start = CoroutineStart.LAZY) { repository.requeueLeftBehind(now()) }

    /** 처음부터 전사한다. 앞서 만든 결과가 있으면 지운다. */
    fun start(recordingId: String, options: TranscriptOptions) = submit { repository.enqueue(recordingId, options, now()) }

    /** 멈췄거나 실패했거나 취소한 것을 저장한 자리부터 잇는다. */
    fun resume(recordingId: String) = submit { repository.resume(recordingId, now()) }

    /** 저장한 자리는 남는다. */
    fun cancel(recordingId: String) {
        scope.launch { repository.cancel(recordingId, now()) }
    }

    /** 화면이 앞에 나왔다. 앱이 죽거나 시간이 다 되어 멈춘 일이 있으면 잇는다. */
    fun onAppVisible() = submit { repository.requeueTimeLimited(now()) }

    private fun submit(change: suspend () -> Unit) {
        scope.launch {
            leftBehind.await()
            change()
            if (repository.next() != null) wake()
        }
    }

    private fun wake() {
        try {
            context.startForegroundService(ProcessingService.intent(context))
        } catch (e: ForegroundServiceStartNotAllowedException) {
            // 그 사이 앱이 뒤로 갔다. 줄은 DB 에 있으니 다음에 앱을 열 때 잇는다.
            Log.i("Processing", "지금은 서비스를 시작할 수 없다: ${e.withoutMessage()}")
        }
    }

    private fun now() = System.currentTimeMillis()
}
