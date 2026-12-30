package app.malgyeol.feature.recording

import app.malgyeol.core.audio.settings.CapturePreferences
import app.malgyeol.core.audio.settings.CaptureSettings
import app.malgyeol.core.common.SpareSpace
import app.malgyeol.core.database.EditRunner
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BrokenSettingsTest {
    @get:Rule val folder = TemporaryFolder()

    /** 녹음기는 시작할 때마다 이 파일을 읽는다. */
    @Test
    fun `녹음 설정 파일이 깨져 있으면 기본값으로 읽는다`() = runBlocking<Unit> {
        val context = RuntimeEnvironment.getApplication()
        context.filesDir.resolve("datastore").apply { mkdirs() }.resolve("capture.preferences_pb").writeBytes(ByteArray(64) { 0x7f })
        val edits = EditRunner(SpareSpace(folder.root.resolve("spare")) { 0 }, CoroutineScope(Dispatchers.IO))
        assertThat(CaptureSettings(context, edits).preferences.first()).isEqualTo(CapturePreferences())
    }
}
