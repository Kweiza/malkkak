package app.malgyeol.core.modelmanager

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import app.malgyeol.core.common.Edits
import app.malgyeol.core.common.SettingsFile
import app.malgyeol.core.common.startOver
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.modelStore: DataStore<Preferences> by preferencesDataStore("models", startOver())

@Singleton
class ModelSettings internal constructor(private val file: SettingsFile) {
    @Inject constructor(@ApplicationContext context: Context, edits: Edits) : this(SettingsFile(context.modelStore, edits))

    /** 파일로 설치하는 판의 첫 실행 안내를 닫았는가. 내려받는 판은 앱을 켤 때마다 안내하므로 남기지 않는다. */
    val isGuideSeen: Flow<Boolean> = file.data.map { it[GUIDE_SEEN] ?: false }

    suspend fun markGuideSeen() {
        file.change { it[GUIDE_SEEN] = true }
    }

    /** 이 휴대폰은 녹음만 된다고 알린 것을 닫았는가. */
    val isRecordOnlySeen: Flow<Boolean> = file.data.map { it[RECORD_ONLY_SEEN] ?: false }

    suspend fun markRecordOnlySeen() {
        file.change { it[RECORD_ONLY_SEEN] = true }
    }

    /** 없어도 되는 모델을 받기로 했는가. 아직 권하지 않았으면 null 이고, 권했는데 답하지 않은 것은 받지 않기로 한 것과 같다. */
    val wantsOptional: Flow<Boolean?> = file.data.map { it[WANTS_OPTIONAL] }

    suspend fun noteWantsOptional(isWanted: Boolean) {
        file.note { it[WANTS_OPTIONAL] = isWanted }
    }

    private companion object {
        val GUIDE_SEEN = booleanPreferencesKey("guide_seen")
        val RECORD_ONLY_SEEN = booleanPreferencesKey("record_only_seen")
        val WANTS_OPTIONAL = booleanPreferencesKey("wants_optional")
    }
}
