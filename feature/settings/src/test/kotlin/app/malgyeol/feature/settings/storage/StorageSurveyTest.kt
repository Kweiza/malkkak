package app.malgyeol.feature.settings.storage

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import app.malgyeol.core.common.ProcessSession
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.database.MalgyeolDatabase
import app.malgyeol.core.database.RecordingRepository
import app.malgyeol.core.database.model.NewRecording
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StorageSurveyTest {
    @get:Rule val folder = TemporaryFolder()
    private lateinit var database: MalgyeolDatabase
    private val files by lazy { RecordingFiles(folder.newFolder("recordings")) }
    private val recordings by lazy { RecordingRepository(database, ProcessSession("시험"), files, Dispatchers.IO) }
    private val survey by lazy {
        StorageSurvey(RuntimeEnvironment.getApplication(), files, recordings, Dispatchers.IO, { 700 }, { 900 })
    }

    @Before
    fun setUp() {
        database = Room.databaseBuilder<MalgyeolDatabase>(RuntimeEnvironment.getApplication(), folder.root.resolve("t.db").path)
            .setDriver(BundledSQLiteDriver()).build()
    }

    @After
    fun tearDown() = database.close()

    private fun File.fill(size: Int) = apply { parentFile?.mkdirs(); writeBytes(ByteArray(size)) }

    private suspend fun recording(id: String, isSaved: Boolean) {
        files.audio(id).fill(100)
        files.original(id, "m4a").fill(30)
        recordings.begin(NewRecording(id, id, 0, null, 48_000, 1))
        if (isSaved) recordings.finish(id, 1_000, 130)
    }

    @Test
    fun `녹음과 원본과 잠깐 만든 소리를 갈라 센다`() = runBlocking<Unit> {
        recording("a", isSaved = true)
        files.waveform("a").fill(5)
        files.speech("a").fill(40)
        files.audio("b").fill(200)
        val use = survey.measure()
        assertThat(use.recordings).isEqualTo(Amount(2, 305))
        assertThat(use.originals).isEqualTo(Amount(1, 30))
        assertThat(use.temporary).isAtLeast(40)
        assertThat(use.models).isEqualTo(700)
        assertThat(use.free).isEqualTo(900)
    }

    @Test
    fun `원본만 지우고 녹음은 남기며 아직 끝나지 않은 것은 건드리지 않는다`() = runBlocking<Unit> {
        recording("a", isSaved = true)
        recording("b", isSaved = false)
        survey.deleteOriginals()
        assertThat(files.storedOriginal("a")).isNull()
        assertThat(files.audio("a").length()).isEqualTo(100)
        assertThat(files.storedOriginal("b")?.length()).isEqualTo(30)
    }
}
