package app.malgyeol.feature.settings.lock

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.datastore.core.DataMigration
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.preferencesDataStore
import androidx.datastore.preferences.preferencesDataStoreFile
import app.malgyeol.core.common.ApplicationScope
import app.malgyeol.core.common.Edits
import app.malgyeol.core.common.SettingsFile
import app.malgyeol.core.common.startOver
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** [READING] 은 설정을 아직 읽지 못한 때다. 잠갔는지 모르니 아무것도 보이지 않는다. */
enum class LockState { READING, LOCKED, OPEN }

private const val FILE = "lock"
private val IS_ON = booleanPreferencesKey("is_on")

private val Context.lockStore: DataStore<Preferences> by preferencesDataStore(
    FILE, startOver(), produceMigrations = { listOf(LostLock(it.preferencesDataStoreFile(FILE))) },
)

/**
 * 잠금 설정을 잃었으면 잠갔던 것으로 친다. 주인은 확인하고 끌 수 있지만, 열린 채로 시작하면 남이 녹음을 본다.
 *
 * [file] 은 켤지 끌지를 적을 때 처음 생긴다. 있는데 그 값이 없으면 잃은 것이다. 깨진 파일은 [startOver] 를 거쳐, 잘려서 빈 파일은 그대로
 * 빈 설정으로 읽혀 여기에 온다.
 */
internal class LostLock(private val file: File) : DataMigration<Preferences> {
    override suspend fun shouldMigrate(currentData: Preferences): Boolean = IS_ON !in currentData && file.exists()
    override suspend fun migrate(currentData: Preferences): Preferences = preferencesOf(IS_ON to true)
    override suspend fun cleanUp() = Unit
}

/**
 * 앱을 열 때 본인인지 확인할지, 지금 확인을 받은 상태인지.
 *
 * 화면이 다시 보이는 첫 장면부터 잠겨 있어야 한다. 그래서 흐름 대신 화면이 바로 읽는 상태로 둔다.
 * 앱을 새로 띄우면 늘 잠긴 채로 시작한다.
 */
@Singleton
class AppLock internal constructor(
    private val file: SettingsFile,
    scope: CoroutineScope,
    private val now: () -> Long,
) {
    @Inject constructor(@ApplicationContext context: Context, edits: Edits, @ApplicationScope scope: CoroutineScope) :
        this(SettingsFile(context.lockStore, edits), scope, SystemClock::elapsedRealtime)

    /** 읽기 전이면 null. */
    var isOn: Boolean? by mutableStateOf(null)
        private set
    private var isUnlocked by mutableStateOf(false)
    private var hiddenAt: Long? = null

    init {
        scope.launch { file.data.collect { isOn = it[IS_ON] ?: false } }
    }

    val state: LockState
        get() = when {
            isOn == null -> LockState.READING
            isOn == false || isUnlocked -> LockState.OPEN
            else -> LockState.LOCKED
        }

    /** 앱의 화면이 모두 가려졌다. */
    fun onHidden() {
        hiddenAt = now()
    }

    /** 파일을 고르거나 공유하느라 잠깐 다녀온 것은 다시 묻지 않는다. */
    fun onVisible() {
        if (hiddenAt?.let { now() - it >= GRACE_MILLIS } == true) isUnlocked = false
        hiddenAt = null
    }

    fun unlock() {
        isUnlocked = true
        // 확인하는 창이 앱을 가리기도 한다. 방금 확인했으니 1분은 지금부터 센다.
        if (hiddenAt != null) hiddenAt = now()
    }

    /** 본인을 확인한 뒤에 부른다. 켠 자리에서 바로 잠기지 않는다. */
    suspend fun setOn(isOn: Boolean) {
        unlock()
        file.change { it[IS_ON] = isOn }
    }

    internal companion object {
        const val GRACE_MILLIS = 60_000L
    }
}
