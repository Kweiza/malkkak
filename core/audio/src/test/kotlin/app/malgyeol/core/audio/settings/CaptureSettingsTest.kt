package app.malgyeol.core.audio.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import app.malgyeol.core.common.Edits
import app.malgyeol.core.common.SettingsFile
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CaptureSettingsTest {
    @get:Rule val folder = TemporaryFolder()

    private object Direct : Edits {
        override fun launch(edit: suspend () -> Unit) = error("부르지 않는다")
        override suspend fun <T : Any> run(edit: suspend () -> T): T? = edit()
        override suspend fun <T : Any> quietly(edit: suspend () -> T): T? = edit()
    }

    @Test
    fun `잇달아 바꾼 것이 서로를 되돌리지 않는다`() = runBlocking<Unit> {
        val settings = CaptureSettings(SettingsFile(PreferenceDataStoreFactory.create { folder.root.resolve("s.preferences_pb") }, Direct))
        settings.changeProcessing { copy(noiseSuppression = true) }
        settings.changeProcessing { copy(automaticGain = true) }
        assertThat(settings.preferences.first().processing)
            .isEqualTo(VoiceProcessing(noiseSuppression = true, automaticGain = true, echoCancellation = false))
    }
}
