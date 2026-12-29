package app.malgyeol.core.common

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.flow.Flow

/**
 * 설정 파일 하나를 읽고 적는다. 앱의 설정은 모두 이것으로 적는다.
 *
 * 적지 못하면 값은 적혀 있던 그대로다. [data] 를 보이는 화면도 그 값에 머문다.
 */
class SettingsFile(private val store: DataStore<Preferences>, private val edits: Edits) {
    val data: Flow<Preferences> = store.data

    /** 사람이 바꿨다. 적지 못하면 앱이 알린다. @return 적었으면 true. */
    suspend fun change(change: (MutablePreferences) -> Unit): Boolean = edits.run { store.edit { change(it) } } != null

    /** 앱이 스스로 남긴다. 적지 못하면 말없이 넘어간다. */
    suspend fun note(change: (MutablePreferences) -> Unit) {
        edits.quietly { store.edit { change(it) } }
    }
}
