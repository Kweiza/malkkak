package app.malgyeol.feature.export

import android.content.Context
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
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
import java.io.File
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
    private val writer = ExportWriter(context, TemporaryExports(context, Dispatchers.IO), Dispatchers.IO)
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

    /** 저장을 맡는 것은 앱에 하나뿐이라 화면을 다시 만들어도 그대로다. */
    private fun TestScope.saver() = ExportSaver(writer, context.getSharedPreferences("exports", Context.MODE_PRIVATE), backgroundScope)

    /** 메모 하나가 있고, [said] 면 글도 한 줄 있다. */
    private fun versions(said: Boolean): ExportVersions {
        val lines = listOf(ExportUtterance(0, 400, ExportSpeaker.NotSeparated, listOf(ExportSpan("네", time = null)))).takeIf { said }.orEmpty()
        val document = ExportDocument("회의", OffsetDateTime.parse("2026-12-29T15:04:05+09:00"), 60_000, TextVersion.ORIGINAL, lines, listOf(ExportMark(1_000, MEMO)))
        return ExportVersions(document, document.copy(version = TextVersion.EDITED, utterances = lines.map { it.copy(spans = listOf(ExportSpan("고친 말", time = null))) }))
    }

    /** 「회의」 녹음의 내보내기 화면. */
    private suspend fun TestScope.viewModel(
        saver: ExportSaver = saver(),
        saved: SavedStateHandle = SavedStateHandle(),
        versions: Flow<ExportVersions> = flowOf(versions(said = true)),
    ): ExportViewModel {
        val files = RecordingFiles(folder.root.resolve("recordings"))
        val recordings = RecordingRepository(database, ProcessSession("시험"), files, Dispatchers.IO)
        if (recordings.observeDetail(ID).first() == null) recordings.begin(NewRecording(ID, "회의", 0, null, 48_000, 1))
        val viewModel = ExportViewModel(ID, saved, context, recordings, { versions }, files, writer, saver, Dispatchers.IO)
        backgroundScope.launch { viewModel.state.collect {} }
        viewModel.state.filterNotNull().first()
        return viewModel
    }

    /** 저장을 누르고 저장할 자리를 고르러 갔다. */
    private suspend fun ExportViewModel.ask(): ExportPayload.Stored {
        save()
        return toSave.filterNotNull().first().also(::onAsk)
    }

    /** 앱이 꺼졌다 다시 떠도 시스템이 돌려주는 것. */
    private fun SavedStateHandle.afterDeath() = SavedStateHandle(keys().associateWith { get<Any>(it) })

    private suspend fun ExportSaver.settled() = state.first { it != SaveState.Working }

    private fun temporary(): List<File> = context.cacheDir.resolve("exports").listFiles().orEmpty().toList()

    @Test
    fun `메모를 끄자마자 내보내도 메모가 나가지 않는다`() = runTest {
        val viewModel = viewModel()
        fun written() = (viewModel.payload() as ExportPayload.Written).render()

        viewModel.pick { it.copy(choice = ExportChoice.Text(ExportFormat.TXT), includeMarks = true) }
        viewModel.state.filterNotNull().first { it.options.includeMarks }
        assertThat(written()).contains(MEMO)

        // 화면이 새 상태를 받기 전이다.
        viewModel.pick { it.copy(includeMarks = false) }
        assertThat(viewModel.state.value!!.options.includeMarks).isTrue()
        assertThat(written()).doesNotContain(MEMO)
    }

    @Test
    fun `고른 자리에 고른 대로 쓰고 나면 잠깐 만든 파일은 남지 않는다`() = runTest {
        val saver = saver()
        val viewModel = viewModel(saver)
        viewModel.pick { it.copy(choice = ExportChoice.Text(ExportFormat.TXT)) }
        assertThat(viewModel.ask().name).isEqualTo("회의.txt")
        assertThat(viewModel.toSave.value).isNull()
        assertThat(temporary()).hasSize(1)

        val target = folder.newFile("회의.txt")
        viewModel.saveTo(Uri.fromFile(target))
        assertThat(saver.settled()).isEqualTo(SaveState.Saved)
        assertThat(target.readText()).contains("고친 말")
        assertThat(temporary()).isEmpty()
    }

    @Test
    fun `자리를 고르지 않고 돌아오면 쓰지 않고 잠깐 만든 파일도 치운다`() = runTest {
        val saver = saver()
        val viewModel = viewModel(saver)
        viewModel.pick { it.copy(choice = ExportChoice.Text(ExportFormat.TXT)) }
        viewModel.ask()
        viewModel.saveTo(null)
        while (temporary().isNotEmpty()) testScheduler.advanceUntilIdle()
        assertThat(saver.state.value).isEqualTo(SaveState.Idle)
    }

    /** 자리를 고르는 사이에 전사가 끝나면 그 녹음에는 이제 글이 있다. 메모만 담는다고 보고 고른 파일이다. */
    @Test
    fun `자리를 고르는 사이에 글이 생기거나 앱이 꺼졌다 떠도 고르러 갈 때 보인 것만 쓴다`() = runTest {
        val saver = saver()
        val saved = SavedStateHandle()
        val versions = MutableStateFlow(versions(said = false))
        val before = viewModel(saver, saved, versions)
        before.pick { it.copy(choice = ExportChoice.Text(ExportFormat.TXT)) }

        suspend fun written(back: suspend () -> ExportViewModel): String {
            before.ask()
            versions.value = versions(said = true)
            before.state.filterNotNull().first { it.hasText }
            val target = folder.newFile()
            back().saveTo(Uri.fromFile(target))
            assertThat(saver.settled()).isEqualTo(SaveState.Saved)
            saver.acknowledge()
            versions.value = versions(said = false)
            before.state.filterNotNull().first { !it.hasText }
            return target.readText()
        }
        for (text in listOf(written { before }, written { viewModel(saver, saved.afterDeath(), versions) })) {
            assertThat(text).contains(MEMO)
            assertThat(text).doesNotContain("고친 말")
        }
    }

    @Test
    fun `자리를 고르는 사이에 내보낼 것이 없어졌으면 이번에 만든 빈 문서를 지운다`() = runTest {
        val files = installFilesApp()
        val saver = saver()
        val saved = SavedStateHandle()
        val before = viewModel(saver, saved)
        before.pick { it.copy(choice = ExportChoice.Text(ExportFormat.SRT)) }
        before.ask()

        temporary().forEach(File::delete)
        files.modifiedAt = System.currentTimeMillis()
        viewModel(saver, saved.afterDeath()).saveTo(FilesApp.DOCUMENT)
        assertThat(saver.settled()).isEqualTo(SaveState.Failed)
        assertThat(files.asked).containsExactly("지우기")
    }

    private companion object {
        const val ID = "a"
        const val MEMO = "혼자 볼 것"
    }
}
