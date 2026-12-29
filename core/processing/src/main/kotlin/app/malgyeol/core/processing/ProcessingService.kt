package app.malgyeol.core.processing

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.PowerManager
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import app.malgyeol.core.common.ApplicationScope
import app.malgyeol.core.database.ProcessingRepository
import app.malgyeol.core.database.model.PauseReason
import app.malgyeol.core.database.model.ProcessingStatus
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch

/**
 * 처리하는 동안 프로세스와 CPU 를 붙잡아 두는 자리. 처리 자체는 [RecordingProcessor] 가 한다.
 *
 * 종류는 `mediaProcessing` 이다(소리 파일을 다른 꼴로 바꾸는 오래 걸리는 일). 시스템이 24시간에 6시간까지
 * 허락하고, 다 쓰면 [onTimeout] 을 부른다. 이 종류가 없던 Android 14 에서는 `dataSync` 이고 시간 제한이 없다. 죽은 뒤 되살려 달라고 하지 않는다. 앱을 열면 저장한 자리부터 잇는다.
 */
@AndroidEntryPoint
class ProcessingService : LifecycleService() {
    @Inject lateinit var processor: RecordingProcessor
    @Inject lateinit var repository: ProcessingRepository
    @Inject lateinit var notifications: ProcessingNotification
    @Inject @ApplicationScope lateinit var applicationScope: CoroutineScope

    private var worker: Job? = null
    private var lastStartId = 0
    private val wakeLock by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "malgyeol:processing")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        lastStartId = startId
        // ServiceCompat 은 쓰지 않는다. Android 14 에 있던 종류만 넘기고 mediaProcessing 은 지워 버려, 시스템이 앱을 죽인다.
        startForeground(ProcessingNotification.ID, notifications.build(null), FOREGROUND_TYPE)
        if (worker == null) work()
        return START_NOT_STICKY
    }

    private fun work() {
        wakeLock.acquire(TIME_LIMIT_MILLIS)
        worker = lifecycleScope.launch {
            // 줄이 빈 것을 본 뒤에 새 일이 들어왔으면 stopSelfResult 가 거절한다. 그러면 다시 본다.
            do processor.drain() while (!stopSelfResult(lastStartId))
        }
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
        /** 시스템이 허락하는 시간과 같다. 어떤 까닭으로든 놓지 못해도 여기서 풀린다. */
        const val TIME_LIMIT_MILLIS = 6 * 60 * 60_000L

        val FOREGROUND_TYPE =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
            else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC

        fun intent(context: Context) = Intent(context, ProcessingService::class.java)
    }
}
