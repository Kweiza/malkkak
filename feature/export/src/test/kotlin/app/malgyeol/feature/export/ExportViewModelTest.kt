package app.malgyeol.feature.export

import android.content.Context
import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import app.malgyeol.core.common.ProcessSession
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.database.MalgyeolDatabase
import app.malgyeol.core.database.RecordingRepository
import app.malgyeol.core.database.model.NewRecording
import app.malgyeol.core.export.ExportDocument
import app.malgyeol.core.export.ExportFormat
import app.malgyeol.core.export.ExportMark
import app.malgyeol.core.export.ExportSpan
import app.malgyeol.core.export.ExportSpeaker
import app.malgyeol.core.export.ExportUtterance
import app.malgyeol.core.export.TextVersion
import com.google.common.truth.Truth.assertThat
import java.time.OffsetDateTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExportViewModelTest {
    @get:Rule val folder = TemporaryFolder()
    private val context: Context = RuntimeEnvironment.getApplication()
    private lateinit var database: MalgyeolDatabase

    @Before
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
        database = Room.databaseBuilder<MalgyeolDatabase>(context, folder.root.resolve("test.db").path).setDriver(BundledSQLiteDriver()).build()
    }

    @After
    fun tearDown() {
        database.close()
        Dispatchers.resetMain()
    }

    @Test
    fun `메모를 끄자마자 내보내도 메모가 나가지 않는다`() = runTest {
        val files = RecordingFiles(folder.newFolder("recordings"))
        val recordings = RecordingRepository(database, ProcessSession("시험"), files, Dispatchers.IO)
        recordings.begin(NewRecording(ID, "회의", 0, null, 48_000, 1))
        val said = ExportUtterance(0, 400, ExportSpeaker.NotSeparated, listOf(ExportSpan("네", time = null)))
        val document = ExportDocument("회의", OffsetDateTime.parse("2026-12-29T15:04:05+09:00"), 60_000, TextVersion.ORIGINAL, listOf(said), listOf(ExportMark(1_000, MEMO)))
        val writer = ExportWriter(context, TemporaryExports(context, Dispatchers.IO), Dispatchers.IO)
        val viewModel = ExportViewModel(
            ID, context, recordings, { flowOf(ExportVersions(document, document.copy(version = TextVersion.EDITED))) }, files, writer,
            ExportSaver(writer, context.getSharedPreferences("exports", Context.MODE_PRIVATE), backgroundScope), Dispatchers.IO,
        )
        fun written() = (viewModel.payload() as ExportPayload.Written).render()
        backgroundScope.launch { viewModel.state.collect {} }

        viewModel.pick { it.copy(choice = ExportChoice.Text(ExportFormat.TXT), includeMarks = true) }
        viewModel.state.filterNotNull().first { it.options.includeMarks }
        assertThat(written()).contains(MEMO)

        // 화면이 새 상태를 받기 전이다.
        viewModel.pick { it.copy(includeMarks = false) }
        assertThat(viewModel.state.value!!.options.includeMarks).isTrue()
        assertThat(written()).doesNotContain(MEMO)
    }

    private companion object {
        const val ID = "a"
        const val MEMO = "혼자 볼 것"
    }
}
