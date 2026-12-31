package app.malgyeol.core.common

import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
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

    /** 앱이 스스로 남긴다. 적지 못하면 말없이 넘어간다. @return 적었으면 true. */
    suspend fun note(change: (MutablePreferences) -> Unit): Boolean = edits.quietly { store.edit { change(it) } } != null
}

/**
 * 설정 파일이 깨져 읽을 수 없을 때 하는 일: 비우고 처음 켠 것처럼 기본값으로 이어 간다. 설정 파일을 여는 자리마다 준다.
 *
 * 주지 않으면 그 설정을 읽는 화면과 녹음이 튕기고, 앱을 다시 켜도 같다. 앱을 지웠다 깔아야 돌아오는데 그러면 녹음도 사라진다.
 */
fun startOver(): ReplaceFileCorruptionHandler<Preferences> = ReplaceFileCorruptionHandler { emptyPreferences() }
