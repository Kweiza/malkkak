package app.malgyeol.core.processing

import android.app.ForegroundServiceStartNotAllowedException
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.util.Log
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import app.malgyeol.core.common.ApplicationScope
import app.malgyeol.core.common.StartRequests
import app.malgyeol.core.common.withoutMessage
import app.malgyeol.core.database.EditRunner
import app.malgyeol.core.database.ProcessingRepository
import app.malgyeol.core.database.model.PauseReason
import app.malgyeol.core.ui.ForegroundWork
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * 처리하는 동안 프로세스와 CPU 를 붙잡아 두는 자리. 처리 자체는 [RecordingProcessor] 가 한다.
 *
 * 종류와 시간 제한은 [ForegroundWork] 에 있다. 죽은 뒤 되살려 달라고 하지 않는다. 앱을 열면 저장한 자리부터 잇는다.
 */
@AndroidEntryPoint
class ProcessingService : LifecycleService() {
    @Inject lateinit var processor: RecordingProcessor
    @Inject lateinit var repository: ProcessingRepository
    @Inject lateinit var notifications: ProcessingNotification
    @Inject lateinit var handover: QueueHandover
    @Inject lateinit var edits: EditRunner
    @Inject @ApplicationScope lateinit var applicationScope: CoroutineScope

    private var worker: Job? = null
    private val starts = StartRequests()
    private val wakeLock by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "malgyeol:processing")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        starts.onReceived(startId)
        val isForeground = ForegroundWork.start(this, ProcessingNotification.ID, notifications.build(null))
        if (worker != null) return START_NOT_STICKY
        if (isForeground) {
            work()
        } else {
            // 앱이 뒤에 있어 서비스를 시작조차 못 할 때와 같다. 줄은 그대로 있으니 시스템의 작업이 비운다.
            handover.schedule()
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    private fun work() {
        wakeLock.acquire(ForegroundWork.TIME_LIMIT_MILLIS)
        worker = lifecycleScope.launch {
            starts.handleAll(::stopSelfResult) { processor.drain(notifications::showSettled) }
        }
        lifecycleScope.launch { notifications.follow(repository.observeStatuses(), ProcessingNotification.ID) }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // 몇 초 안에 멈추지 않으면 시스템이 앱을 죽인다. 저장은 조각마다 끝나 있으니 바로 멈춘다.
        applicationScope.launch { edits.quietly { repository.pauseAll(PauseReason.TIME_LIMIT, System.currentTimeMillis()) } }
        notifications.showTimeLimit()
        stopSelf()
    }

    override fun onDestroy() {
        if (wakeLock.isHeld) wakeLock.release()
        super.onDestroy()
    }

    internal companion object {
        /** @return 앱이 뒤에 있어 시작할 수 없으면 false */
        fun start(context: Context): Boolean = try {
            context.startForegroundService(Intent(context, ProcessingService::class.java))
            true
        } catch (e: ForegroundServiceStartNotAllowedException) {
            Log.i("Processing", "앱이 뒤에 있어 서비스를 시작할 수 없다: ${e.withoutMessage()}")
            false
        }
    }
}
