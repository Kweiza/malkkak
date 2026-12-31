package app.malgyeol.core.engine.host

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.Process
import android.os.RemoteException
import app.malgyeol.core.engine.ipc.DiarizeCall
import app.malgyeol.core.engine.ipc.IEngine
import app.malgyeol.core.engine.ipc.IEngineCallback
import app.malgyeol.core.engine.ipc.TranscribeCall
import app.malgyeol.core.inference.EngineFailure
import java.io.File
import java.util.concurrent.Executors

/**
 * 엔진 프로세스의 유일한 구성 요소. 앱 본체가 묶여 있는 동안만 산다.
 *
 * DB 와 녹음 파일의 목록은 모른다. 받은 경로의 파일을 읽어 결과를 돌려줄 뿐이라 언제 죽어도 잃을 것이 없다.
 */
internal class EngineService : Service() {
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "engine") }

    @Volatile private var isWorking = false

    private val binder = object : IEngine.Stub() {
        override fun processId(): Int = Process.myPid()

        override fun transcribe(call: TranscribeCall, callback: IEngineCallback) =
            start(TranscribeJob(call, libraries = File(applicationInfo.nativeLibraryDir)), callback)

        override fun diarize(call: DiarizeCall, callback: IEngineCallback) = start(DiarizeJob(call), callback)
    }

    override fun onBind(intent: Intent): IBinder = binder

    override fun onUnbind(intent: Intent): Boolean {
        // 본체가 일을 버렸거나 죽었다. 받을 곳 없는 계산이 녹음이나 다음 일과 CPU 를 다투지 않게 프로세스째 끝낸다.
        if (isWorking) Process.killProcess(Process.myPid())
        return false
    }

    override fun onDestroy() {
        worker.shutdown()
        super.onDestroy()
    }

    private fun start(job: EngineJob, callback: IEngineCallback) {
        isWorking = true
        worker.execute {
            if (job.yieldsToRecording) Process.setThreadPriority(YIELDING_PRIORITY)
            try {
                val outcome = attempt(job, callback)
                isWorking = false
                when (outcome) {
                    Outcome.Finished -> callback.onFinished()
                    Outcome.Cancelled -> callback.onCancelled()
                    is Outcome.Failed -> callback.onFailed(outcome.failure.name, outcome.detail)
                }
            } catch (_: RemoteException) {
                // 앱 본체가 죽었다. 알릴 곳이 없고, 저장된 자리부터 다음에 이어 간다.
            }
        }
    }

    private fun attempt(job: EngineJob, callback: IEngineCallback): Outcome = try {
        job.run(callback)
    } catch (e: OutOfMemoryError) {
        Outcome.Failed(EngineFailure.OUT_OF_MEMORY, "java heap: ${e.message}")
    } catch (e: RuntimeException) {
        Outcome.Failed(EngineFailure.INTERNAL, e.javaClass.simpleName)
    }

    private companion object {
        /**
         * 계산하는 스레드들도 이 스레드가 만들어 같은 우선순위를 물려받는다. 프로세스는 일마다 새로 뜨므로 되돌리지 않는다.
         *
         * 배경 우선순위(10)부터는 시스템이 느린 코어로만 몰아 조각이 밀린다. 그 바로 앞에 둔다.
         */
        const val YIELDING_PRIORITY = Process.THREAD_PRIORITY_BACKGROUND + Process.THREAD_PRIORITY_MORE_FAVORABLE
    }
}
