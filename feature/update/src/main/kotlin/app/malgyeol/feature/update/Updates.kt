package app.malgyeol.feature.update

import app.malgyeol.core.common.ApplicationScope
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 앱 모듈만 아는 값. */
data class InstalledApp(val versionName: String)

/** 새 버전이 나왔는지 묻고 들은 것을 남긴다. 녹음과 전사는 이것을 모르고, 이것을 기다리지도 않는다. */
@Singleton
internal class Updates(
    private val settings: UpdateSettings,
    private val server: ReleaseServer,
    app: InstalledApp,
    private val scope: CoroutineScope,
    private val now: () -> Long,
) {
    @Inject constructor(settings: UpdateSettings, server: ReleaseServer, app: InstalledApp, @ApplicationScope scope: CoroutineScope) :
        this(settings, server, app, scope, System::currentTimeMillis)

    val installed: AppVersion? = AppVersion.ofInstalled(app.versionName)
    val record: Flow<UpdateRecord> = settings.record

    /** 한 번에 하나만 묻는다. */
    private val turn = Mutex()

    /** 켜 두었고 물을 때가 되었으면 묻는다. */
    suspend fun askIfDue() {
        inTurn {
            val record = record.first()
            if (record.isOn && record.isDue(now())) ask()
        }
    }

    /** 사용자가 시켰다. 언제 물었든 다시 묻는다. @return 답을 들었으면 true. */
    suspend fun askNow(): Boolean = inTurn(::ask)

    suspend fun setOn(isOn: Boolean) = settings.setOn(isOn)

    suspend fun dismiss(version: AppVersion) = settings.dismiss(version)

    private suspend fun ask(): Boolean {
        // 묻기 전에 적는다. 묻는 도중에 앱이 꺼져도 다음에 켤 때 곧바로 되풀이하지 않는다. 적을 수 없으면 묻지 않는다.
        if (!settings.noteAsking(now())) return false
        return settings.noteLatest(server.latest() ?: return false)
    }

    /** 시킨 화면이 먼저 닫혀도 끝까지 한다. */
    private suspend fun <T> inTurn(ask: suspend () -> T): T = scope.async { turn.withLock { ask() } }.await()
}
