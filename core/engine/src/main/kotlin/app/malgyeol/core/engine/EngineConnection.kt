package app.malgyeol.core.engine

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Process
import android.os.RemoteException
import app.malgyeol.core.engine.host.EngineService
import app.malgyeol.core.engine.ipc.IEngine
import app.malgyeol.core.inference.EngineException
import app.malgyeol.core.inference.EngineFailure
import java.util.concurrent.Executors
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/** 엔진 프로세스와의 연결 하나. 프로세스가 저절로 죽으면 까닭을 붙여 [onDied] 를 한 번 부른다. */
internal class EngineConnection(private val context: Context, private val onDied: (EngineException) -> Unit) {
    private val connected = CompletableDeferred<IEngine>()
    private val events = Executors.newSingleThreadExecutor()
    @Volatile private var binder: IBinder? = null
    @Volatile private var pid = 0

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            val engine = IEngine.Stub.asInterface(service)
            try {
                pid = engine.processId()
                binder = service
                connected.complete(engine)
            } catch (_: RemoteException) {
                died()
            }
        }

        override fun onServiceDisconnected(name: ComponentName) = died()

        override fun onBindingDied(name: ComponentName) = died()
    }

    /** 프로세스가 뜰 때까지 기다린다. */
    suspend fun open(): IEngine {
        val isBound = context.bindService(
            Intent(context, EngineService::class.java), Context.BIND_AUTO_CREATE, events, connection,
        )
        if (!isBound) throw EngineException(EngineFailure.INTERNAL, "엔진 서비스에 묶지 못했다")
        return connected.await()
    }

    /** 일을 마친 엔진을 놓는다. */
    fun close() {
        context.unbindService(connection)
        events.shutdown()
    }

    /**
     * 하던 계산을 그 자리에서 버리고 엔진 프로세스를 끝낸다. 메모리가 돌아온 뒤에 돌아간다.
     *
     * 멈추라고 부탁하면 돌던 그래프가 끝나야 멈추고, 긴 조각에서는 그것이 몇 초다. 어느 장치에서 돌든 프로세스를 끝내면
     * 시스템이 모두 거둬 간다. 저장은 본체가 하므로 잃는 것은 풀던 조각뿐이다.
     */
    suspend fun kill() {
        val engine = binder
        val isDead = CompletableDeferred<Unit>()
        try {
            engine?.linkToDeath({ isDead.complete(Unit) }, 0)
        } catch (_: RemoteException) {
            isDead.complete(Unit)
        }
        // 묶인 채로 죽이면 시스템이 엔진을 다시 띄운다. 먼저 푼다.
        close()
        if (engine == null || isDead.isCompleted) return
        Process.killProcess(pid)
        withTimeoutOrNull(DEATH_TIMEOUT) { isDead.await() }
    }

    private fun died() {
        val cause = lastExit(pid)
        connected.completeExceptionally(cause)
        onDied(cause)
    }

    /** 시스템이 적어 둔 종료 까닭. 죽음을 알린 뒤 조금 늦게 적힐 수 있어 잠깐 기다려 본다. */
    private fun lastExit(pid: Int): EngineException {
        val manager = context.getSystemService(ActivityManager::class.java)
        repeat(EXIT_INFO_TRIES) {
            if (pid != 0) {
                manager.getHistoricalProcessExitReasons(null, pid, 1).firstOrNull()?.let { return it.toException() }
            }
            Thread.sleep(EXIT_INFO_WAIT_MILLIS)
        }
        return EngineException(EngineFailure.ENGINE_DIED, "까닭을 모른다")
    }

    private companion object {
        /** 다음 단계가 다른 모델을 올리기 전에 이 모델의 메모리가 돌아와야 한다. */
        val DEATH_TIMEOUT = 10.seconds
        const val EXIT_INFO_TRIES = 10
        const val EXIT_INFO_WAIT_MILLIS = 100L
    }
}

private fun ApplicationExitInfo.toException(): EngineException = EngineException(
    if (isOutOfMemory(reason, description)) EngineFailure.OUT_OF_MEMORY else EngineFailure.ENGINE_DIED,
    "종료 까닭 $reason, 상태 $status, ${description.orEmpty()}".take(MAX_DETAIL),
)

private const val MAX_DETAIL = 300

/**
 * Android 17 은 앱마다 메모리 한도를 두고, 넘으면 죽인다. 전용 까닭(REASON_MEMORY_LIMITER)은 17 QPR2 부터
 * 나오고 그 전에는 REASON_OTHER 에 설명만 붙는다.
 * https://developer.android.com/about/versions/17/behavior-changes-all
 */
internal fun isOutOfMemory(reason: Int, description: String?): Boolean = when (reason) {
    ApplicationExitInfo.REASON_LOW_MEMORY, REASON_MEMORY_LIMITER -> true
    ApplicationExitInfo.REASON_OTHER -> description.orEmpty().contains("MemoryLimiter")
    else -> false
}

internal const val REASON_MEMORY_LIMITER = 17
