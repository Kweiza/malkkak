package app.malgyeol.core.importer

import android.app.NotificationManager
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch

/**
 * 가져오는 동안 프로세스와 CPU, 그리고 건네받은 파일을 읽을 권한을 붙잡아 두는 자리. 일은 [ImportQueue] 가 한다.
 *
 * 파일 주소를 서비스에 다시 건네는 까닭은 권한이 받은 화면의 수명과 같기 때문이다. 그 화면은 바로 닫힌다.
 * 종류를 정한 까닭과 시간 제한은 `ProcessingService` 와 같다.
 */
@AndroidEntryPoint
class ImportService : LifecycleService() {
    @Inject lateinit var queue: ImportQueue
    @Inject lateinit var notifications: ImportNotification

    private val adding = mutableListOf<Job>()
    private var worker: Job? = null
    private var lastStartId = 0

    /** 다 하기 전에 서비스가 끝나면 남은 파일에 적을 까닭. */
    private var problemIfDestroyed = ImportProblem.NOT_SAVED
    private val wakeLock by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "malgyeol:import")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        lastStartId = startId
        if (intent?.action == ACTION_CANCEL) queue.cancelAll()
        // ServiceCompat 은 mediaProcessing 을 모르고 지워 버린다. 직접 부른다.
        startForeground(ImportNotification.ID, notifications.progress(queue.items.value), FOREGROUND_TYPE)
        val uris = intent?.clipData?.let { clip -> (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri } }.orEmpty()
        val folderId = intent?.takeIf { it.hasExtra(EXTRA_FOLDER) }?.getLongExtra(EXTRA_FOLDER, 0)
        adding += lifecycleScope.launch { queue.add(uris, folderId) }
        if (worker == null) work()
        return START_NOT_STICKY
    }

    private fun work() {
        wakeLock.acquire(TIME_LIMIT_MILLIS)
        worker = lifecycleScope.launch {
            do {
                adding.toList().joinAll()
                queue.drain()
                // 그 사이 새 파일이 들어왔으면 stopSelfResult 가 거절한다. 그러면 다시 본다.
            } while (adding.any(Job::isActive) || !stopSelfResult(lastStartId))
        }
        lifecycleScope.launch {
            val manager = getSystemService(NotificationManager::class.java)
            queue.items.collect {
                manager.notify(ImportNotification.ID, notifications.progress(it))
                // 쉬는 동안의 값은 마지막 것만 온다. 자주 바꾸면 시스템이 버리고, 알림을 그리느라 해독도 느려진다.
                delay(NOTIFY_EVERY_MILLIS)
            }
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // 몇 초 안에 멈추지 않으면 시스템이 앱을 죽인다.
        problemIfDestroyed = ImportProblem.TIME_LIMIT
        stopSelf()
    }

    override fun onDestroy() {
        worker?.cancel()
        queue.abort(problemIfDestroyed)
        if (wakeLock.isHeld) wakeLock.release()
        notifications.showResult(queue.items.value)
        super.onDestroy()
    }

    internal companion object {
        const val ACTION_CANCEL = "app.malgyeol.import.CANCEL"
        private const val EXTRA_FOLDER = "folder"
        private const val NOTIFY_EVERY_MILLIS = 1_000L

        /** 시스템이 허락하는 시간과 같다. 어떤 까닭으로든 놓지 못해도 여기서 풀린다. */
        private const val TIME_LIMIT_MILLIS = 6 * 60 * 60_000L

        private val FOREGROUND_TYPE =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
            else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC

        /**
         * 읽을 권한은 ClipData 에 담긴 주소에만 따라간다.
         *
         * @param passPermission 이 앱에 없는 권한을 넘기려 하면 시스템이 SecurityException 을 던진다.
         */
        fun intent(context: Context, uris: List<Uri>, folderId: Long?, passPermission: Boolean): Intent {
            val clip = ClipData.newRawUri(null, uris.first())
            uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
            val intent = Intent(context, ImportService::class.java)
            if (passPermission) intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            intent.clipData = clip
            if (folderId != null) intent.putExtra(EXTRA_FOLDER, folderId)
            return intent
        }
    }
}
