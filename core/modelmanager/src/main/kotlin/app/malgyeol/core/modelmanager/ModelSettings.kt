package app.malgyeol.core.modelmanager

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.modelStore: DataStore<Preferences> by preferencesDataStore("models")

@Singleton
class ModelSettings internal constructor(private val store: DataStore<Preferences>) {
    @Inject constructor(@ApplicationContext context: Context) : this(context.modelStore)

    /** 몇 GB 를 받으므로 Wi-Fi 만 쓰는 것이 기본이다. */
    val isWifiOnly: Flow<Boolean> = store.data.map { it[WIFI_ONLY] ?: true }

    /** 첫 실행 안내를 닫았는가. */
    val isGuideSeen: Flow<Boolean> = store.data.map { it[GUIDE_SEEN] ?: false }

    suspend fun setWifiOnly(isOn: Boolean) {
        store.edit { it[WIFI_ONLY] = isOn }
    }

    suspend fun markGuideSeen() {
        store.edit { it[GUIDE_SEEN] = true }
    }

    private companion object {
        val WIFI_ONLY = booleanPreferencesKey("wifi_only")
        val GUIDE_SEEN = booleanPreferencesKey("guide_seen")
    }
}
