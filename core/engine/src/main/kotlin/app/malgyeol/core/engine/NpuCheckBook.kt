package app.malgyeol.core.engine

import android.content.Context
import android.os.Build
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import app.malgyeol.core.common.Edits
import app.malgyeol.core.common.SettingsFile
import app.malgyeol.core.common.startOver
import app.malgyeol.core.inference.EngineException
import app.malgyeol.core.inference.EngineFailure
import app.malgyeol.core.inference.NpuCheck
import app.malgyeol.core.inference.NpuChecks
import app.malgyeol.core.inference.VerifiedModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.time.Duration.Companion.days
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

private val Context.npuCheckStore: DataStore<Preferences> by preferencesDataStore("npu_check", startOver())

/**
 * NPU 를 확인한 것을 적어 두는 곳. 앱 본체만 쓴다. 확인은 엔진 프로세스가 하고, 그 프로세스는 확인하다 죽을 수 있다.
 *
 * @param device 이것이 달라지면 다시 확인한다. NPU 를 움직이는 것은 시스템과 앱에 든 라이브러리다.
 */
@Singleton
internal class NpuCheckBook internal constructor(
    private val file: SettingsFile,
    private val device: String,
    private val now: () -> Long = System::currentTimeMillis,
) : NpuChecks {
    @Inject constructor(@ApplicationContext context: Context, edits: Edits) : this(
        SettingsFile(context.npuCheckStore, edits),
        "${Build.FINGERPRINT}|${context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime}",
    )

    override val latest: Flow<NpuCheck?> = file.data.map { it.takeIf { saved -> saved[DEVICE] == device }?.toCheck() }

    override fun observe(model: VerifiedModel): Flow<NpuCheck?> = flow {
        val key = model.key()
        emitAll(file.data.map { it.takeIf { saved -> saved.isFor(key) }?.toCheck() })
    }.flowOn(Dispatchers.IO)

    /**
     * [open] 이 여는 전사를 그대로 흘려보낸다. [model] 을 확인한 적이 없으면 확인부터 시키고, 틀린 것을 이미 알면 열지 않는다.
     *
     * 답이 틀린 것은 다시 해도 같으므로 한 번으로 정한다. 답을 보지 못한 것은 메모리가 모자라 엔진이 죽은 것일 수도 있어 [MOST_FAILURES]
     * 번까지 해 보고, 그래도 안 되면 [REST] 만큼 쉬었다가 다시 해 본다. 그만두게 한 것은 세지 않는다.
     *
     * @param open 확인을 시키면 그 결과를 받을 것이 온다. 엔진의 스레드에서 불러도 된다. 이미 맞았으면 null 이다.
     */
    fun <T> checked(model: VerifiedModel, open: (onChecked: ((NpuCheck) -> Unit)?) -> Flow<T>): Flow<T> = flow {
        val key = withContext(Dispatchers.IO) { model.key() }
        val known = begin(key)
        if (known != null) {
            if (!known.isRight) throw EngineException(EngineFailure.NPU_FAILED, known.detail)
            return@flow emitAll(open(null))
        }
        val isAnswered = AtomicBoolean()
        val running = open { check ->
            isAnswered.set(true)
            runBlocking { note(key) { it.settle(check) } }
        }
        emitAll(
            running.onCompletion { cause ->
                if (!isAnswered.get()) withContext(NonCancellable) { note(key) { it.end((cause as? EngineException)?.detail) } }
            },
        )
    }

    /** @return 이미 아는 것. 이제 확인해야 하면 null 이고, 확인을 시작한 것으로 적는다. */
    private suspend fun begin(key: String): NpuCheck? {
        note(key) {
            // 앞의 확인이 끝맺은 흔적이 없다. 앱 본체까지 함께 죽은 것이다.
            if (it[IS_RUNNING] == true) it.end("확인하다가 앱이 멈췄다")
            if (it.toCheck() == null) it[IS_RUNNING] = true
        }
        return file.data.first().takeIf { it.isFor(key) }?.toCheck()
    }

    /** 다른 모델이나 다른 때의 것이 적혀 있으면 지우고 새로 적는다. */
    private suspend fun note(key: String, change: (MutablePreferences) -> Unit) = file.note {
        if (!it.isFor(key)) {
            it.clear()
            it[DEVICE] = device
            it[MODEL] = key
        }
        change(it)
    }

    private fun Preferences.isFor(key: String) = this[DEVICE] == device && this[MODEL] == key

    private fun MutablePreferences.settle(check: NpuCheck) {
        remove(IS_RUNNING)
        this[IS_RIGHT] = check.isRight
        this[DETAIL] = check.detail
    }

    /** 답을 보지 못하고 끝났다. [failure] 가 null 이면 그만두게 한 것이다. */
    private fun MutablePreferences.end(failure: String?) {
        remove(IS_RUNNING)
        if (failure == null) return
        this[FAILURES] = (this[FAILURES] ?: 0) + 1
        this[FAILED_AT] = now()
        this[DETAIL] = failure
    }

    private fun Preferences.toCheck(): NpuCheck? {
        val isRight = this[IS_RIGHT] ?: if (isResting()) false else return null
        return NpuCheck(isRight, this[DETAIL].orEmpty())
    }

    /** 시계를 뒤로 돌려도 쉬는 때가 늘어나지 않는다. */
    private fun Preferences.isResting() = (this[FAILURES] ?: 0) >= MOST_FAILURES && abs(now() - (this[FAILED_AT] ?: 0)) < REST.inWholeMilliseconds

    private companion object {
        const val MOST_FAILURES = 2
        val REST = 1.days

        val DEVICE = stringPreferencesKey("device")
        val MODEL = stringPreferencesKey("model")
        val IS_RUNNING = booleanPreferencesKey("is_running")
        val IS_RIGHT = booleanPreferencesKey("is_right")
        val FAILURES = intPreferencesKey("failures")
        val FAILED_AT = longPreferencesKey("failed_at")
        val DETAIL = stringPreferencesKey("detail")
    }
}

/** 파일이 상해 다시 받았으면 다른 것으로 친다. 해시는 그때도 같다. 보는 사이에 사용자가 지웠을 수도 있다. */
private fun VerifiedModel.key(): String = "$sha256|${file.walk().maxOfOrNull(File::lastModified)}"
