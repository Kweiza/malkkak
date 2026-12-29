package app.malgyeol.core.processing

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import app.malgyeol.core.common.ApplicationScope
import app.malgyeol.core.common.StartRequests
import app.malgyeol.core.database.ProcessingRepository
import app.malgyeol.core.database.model.PauseReason
import app.malgyeol.core.database.model.ProcessingStatus
import app.malgyeol.core.ui.ForegroundWork
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.conflate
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
    @Inject @ApplicationScope lateinit var applicationScope: CoroutineScope

    private var worker: Job? = null
    private val starts = StartRequests()
    private val wakeLock by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "malgyeol:processing")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        starts.onReceived(startId)
        ForegroundWork.start(this, ProcessingNotification.ID, notifications.build(null))
        if (worker == null) work()
        return START_NOT_STICKY
    }

    private fun work() {
        wakeLock.acquire(ForegroundWork.TIME_LIMIT_MILLIS)
        worker = lifecycleScope.launch { starts.handleAll(::stopSelfResult) { processor.drain() } }
        lifecycleScope.launch {
            val manager = getSystemService(NotificationManager::class.java)
            repository.observeStatuses().conflate().collect { statuses ->
                val current = statuses.values.firstOrNull { it is ProcessingStatus.Running || it is ProcessingStatus.Paused }
                manager.notify(ProcessingNotification.ID, notifications.build(current))
            }
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // 몇 초 안에 멈추지 않으면 시스템이 앱을 죽인다. 저장은 조각마다 끝나 있으니 바로 멈춘다.
        applicationScope.launch { repository.pauseAll(PauseReason.TIME_LIMIT, System.currentTimeMillis()) }
        notifications.showTimeLimit()
        stopSelf()
    }

    override fun onDestroy() {
        if (wakeLock.isHeld) wakeLock.release()
        super.onDestroy()
    }

    internal companion object {
        fun intent(context: Context) = Intent(context, ProcessingService::class.java)
    }
}
