package app.malgyeol.core.processing.measure

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import app.malgyeol.core.common.Edits
import app.malgyeol.core.common.SettingsFile
import app.malgyeol.core.common.startOver
import app.malgyeol.core.database.model.RunStage
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

private val Context.diagnosticsStore: DataStore<Preferences> by preferencesDataStore("diagnostics", startOver())

/** 단계마다 마지막으로 끝까지 간 것을 잰 값 하나씩. */
@Singleton
class EngineDiagnostics internal constructor(private val file: SettingsFile) {
    @Inject constructor(@ApplicationContext context: Context, edits: Edits) : this(SettingsFile(context.diagnosticsStore, edits))

    /** 아직 돌린 적이 없으면 null. */
    fun observe(stage: RunStage): Flow<EngineMeasurement?> = file.data.map { saved -> saved[stage.key]?.let(::decode) }

    /** 이어서 했는데 새로 처리할 소리가 없었으면 앞서 남긴 것을 둔다. 적지 못해도 전사는 그대로 간다. */
    suspend fun save(stage: RunStage, measurement: EngineMeasurement) {
        if (measurement.audioMillis == 0L) return
        file.note { it[stage.key] = Json.encodeToString(measurement) }
    }

    /** 앱을 올려 항목이 달라졌으면 옛 값은 버린다. 다음에 돌리면 다시 생긴다. */
    private fun decode(json: String): EngineMeasurement? = try {
        Json.decodeFromString<EngineMeasurement>(json)
    } catch (_: SerializationException) {
        null
    }

    private val RunStage.key get() = stringPreferencesKey(name)
}
