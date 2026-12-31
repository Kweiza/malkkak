package app.malgyeol.feature.update

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import app.malgyeol.core.common.Edits
import app.malgyeol.core.common.SettingsFile
import app.malgyeol.core.common.startOver
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

private val Context.updateStore: DataStore<Preferences> by preferencesDataStore("update", startOver())

internal class UpdateSettings(private val file: SettingsFile) {
    @Inject constructor(@ApplicationContext context: Context, edits: Edits) : this(SettingsFile(context.updateStore, edits))

    val record: Flow<UpdateRecord> = file.data.map {
        UpdateRecord(
            isOn = it[IS_ON] ?: true,
            askedAt = it[ASKED_AT],
            failures = it[FAILURES] ?: 0,
            latest = it[LATEST]?.let(AppVersion::parse),
            dismissed = it[DISMISSED]?.let(AppVersion::parse),
        )
    }.catch { e ->
        // 없어도 되는 일이다. 파일을 읽지 못한다고 앱이 튕기면 안 된다. 묻지도 알리지도 않는다.
        if (e is IOException) emit(UpdateRecord(isOn = false)) else throw e
    }

    suspend fun setOn(isOn: Boolean) {
        file.change { it[IS_ON] = isOn }
    }

    suspend fun dismiss(version: AppVersion) {
        file.change { it[DISMISSED] = version.toString() }
    }

    /** 이제 묻는다. 답이 올 때까지는 듣지 못한 것으로 친다. @return 적었으면 true. */
    suspend fun noteAsking(now: Long): Boolean = file.note {
        it[ASKED_AT] = now
        it[FAILURES] = (it[FAILURES] ?: 0) + 1
    }

    suspend fun noteLatest(version: AppVersion): Boolean = file.note {
        it[LATEST] = version.toString()
        it[FAILURES] = 0
    }

    private companion object {
        val IS_ON = booleanPreferencesKey("is_on")
        val ASKED_AT = longPreferencesKey("asked_at")
        val FAILURES = intPreferencesKey("failures")
        val LATEST = stringPreferencesKey("latest")
        val DISMISSED = stringPreferencesKey("dismissed")
    }
}
