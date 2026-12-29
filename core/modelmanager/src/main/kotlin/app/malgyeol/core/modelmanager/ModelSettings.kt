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

    /** 파일로 설치하는 판의 첫 실행 안내를 닫았는가. 내려받는 판은 앱을 켤 때마다 안내하므로 남기지 않는다. */
    val isGuideSeen: Flow<Boolean> = store.data.map { it[GUIDE_SEEN] ?: false }

    suspend fun markGuideSeen() {
        store.edit { it[GUIDE_SEEN] = true }
    }

    private companion object {
        val GUIDE_SEEN = booleanPreferencesKey("guide_seen")
    }
}
