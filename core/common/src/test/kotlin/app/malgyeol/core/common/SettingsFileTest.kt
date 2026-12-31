package app.malgyeol.core.common

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.emptyPreferences
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SettingsFileTest {
    @get:Rule val folder = TemporaryFolder()

    private object Direct : Edits {
        override fun launch(edit: suspend () -> Unit) = error("부르지 않는다")
        override suspend fun <T : Any> run(edit: suspend () -> T): T? = edit()
        override suspend fun <T : Any> quietly(edit: suspend () -> T): T? = edit()
    }

    private val broken by lazy { folder.root.resolve("s.preferences_pb").apply { writeBytes(ByteArray(64) { 0x7f }) } }

    @Test
    fun `깨진 설정 파일은 처음 값으로 다시 시작하고, 그 뒤로는 그대로 적힌다`() = runBlocking<Unit> {
        val first = CoroutineScope(Dispatchers.IO)
        val settings = SettingsFile(PreferenceDataStoreFactory.create(startOver(), scope = first) { broken }, Direct)
        assertThat(settings.data.first()).isEqualTo(emptyPreferences())
        assertThat(settings.change { it[KEY] = true }).isTrue()
        first.coroutineContext.job.cancelAndJoin()

        // 앱을 다시 켰다. 이제 깨진 파일이 아니다.
        val next = SettingsFile(PreferenceDataStoreFactory.create { broken }, Direct)
        assertThat(next.data.first()[KEY]).isTrue()
    }

    private companion object {
        val KEY = booleanPreferencesKey("key")
    }
}
