package app.malgyeol.feature.export

import android.content.Context
import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import app.malgyeol.core.common.ProcessSession
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.database.MalgyeolDatabase
import app.malgyeol.core.database.RecordingRepository
import app.malgyeol.core.database.model.NewRecording
import app.malgyeol.core.document.Document
import app.malgyeol.core.document.DocumentWriter
import app.malgyeol.core.document.Documents
import app.malgyeol.core.document.TemporaryDocuments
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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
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

    /** 메모 하나가 있고, [said] 면 글도 한 줄 있다. */
    private fun versions(said: Boolean): ExportVersions {
        val lines = listOf(ExportUtterance(0, 400, ExportSpeaker.NotSeparated, listOf(ExportSpan("네", time = null)))).takeIf { said }.orEmpty()
        val document = ExportDocument("회의", OffsetDateTime.parse("2026-12-29T15:04:05+09:00"), 60_000, TextVersion.ORIGINAL, lines, listOf(ExportMark(1_000, MEMO)))
        return ExportVersions(document, document.copy(version = TextVersion.EDITED, utterances = lines.map { it.copy(spans = listOf(ExportSpan("고친 말", time = null))) }))
    }

    /** 「회의」 녹음의 내보내기 화면. */
    private suspend fun TestScope.viewModel(
        documents: Documents = documents(),
        versions: Flow<ExportVersions> = flowOf(versions(said = true)),
    ): ExportViewModel {
        val files = RecordingFiles(folder.root.resolve("recordings"))
        val recordings = RecordingRepository(database, ProcessSession("시험"), files, Dispatchers.IO)
        if (recordings.observeDetail(ID).first() == null) recordings.begin(NewRecording(ID, "회의", 0, null, 48_000, 1))
        val viewModel = ExportViewModel(ID, context, recordings, { versions }, files, documents, Dispatchers.IO)
        backgroundScope.launch { viewModel.state.collect {} }
        viewModel.state.filterNotNull().first()
        return viewModel
    }

    private fun TestScope.documents() =
        Documents(DocumentWriter(context, TemporaryDocuments(context, Dispatchers.IO), Dispatchers.IO), context, backgroundScope)

    @Test
    fun `메모를 끄자마자 내보내도 메모가 나가지 않는다`() = runTest {
        val viewModel = viewModel()
        suspend fun written() = (viewModel.document() as Document.Written).render()

        viewModel.pick { it.copy(choice = ExportChoice.Text(ExportFormat.TXT), includeMarks = true) }
        viewModel.state.filterNotNull().first { it.options.includeMarks }
        assertThat(written()).contains(MEMO)

        // 화면이 새 상태를 받기 전이다.
        viewModel.pick { it.copy(includeMarks = false) }
        assertThat(viewModel.state.value!!.options.includeMarks).isTrue()
        assertThat(written()).doesNotContain(MEMO)
    }

    /** 메모만 담는다고 보고 저장을 눌렀다. 자리를 고르는 사이에 전사가 끝나면 그 녹음에는 이제 글이 있다. */
    @Test
    fun `저장을 누른 뒤에 글이 생겨도 누를 때 보인 것만 굳힌다`() = runTest {
        val documents = documents()
        val versions = MutableStateFlow(versions(said = false))
        val viewModel = viewModel(documents, versions)
        viewModel.pick { it.copy(choice = ExportChoice.Text(ExportFormat.TXT)) }
        viewModel.save()
        versions.value = versions(said = true)
        documents.isBusy.first { it }
        viewModel.state.filterNotNull().first { it.hasText }

        fun stored() = context.cacheDir.resolve("exports").listFiles().orEmpty().filter { it.length() > 0 }
        while (stored().isEmpty()) testScheduler.advanceUntilIdle()
        val text = stored().single().readText()
        assertThat(text).contains(MEMO)
        assertThat(text).doesNotContain("고친 말")
    }

    private companion object {
        const val ID = "a"
        const val MEMO = "혼자 볼 것"
    }
}
