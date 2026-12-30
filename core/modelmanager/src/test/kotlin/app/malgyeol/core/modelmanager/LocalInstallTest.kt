package app.malgyeol.core.modelmanager

import app.malgyeol.core.modelmanager.InstallProblem.Kind
import app.malgyeol.core.modelmanager.catalog.ModelCatalog
import app.malgyeol.core.modelmanager.catalog.ModelId
import app.malgyeol.core.modelmanager.catalog.ModelTask
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 고른 파일로 설치한다. 네트워크를 쓰지 않는다. */
class LocalInstallTest {
    @get:Rule val folder = TemporaryFolder()

    private val bytes = modelBytes()
    private val app by lazy { TestApp(folder.newFolder("app"), spec(bytes)) }

    @After fun tearDown() = app.close()

    private fun picked(name: String, content: ByteArray): String =
        File(folder.root, name).apply { writeBytes(content) }.path

    @Test
    fun `고른 파일을 크기로 알아보고 확인해 설치한다`() = runBlocking<Unit> {
        val uri = picked("아무 이름.bin", bytes)
        assertThat(app.manager.installFiles(listOf(uri))).isEmpty()
        assertThat(app.awaitInstalled().file.readBytes()).isEqualTo(bytes)
        // 확인이 먼저 끝나고, 작업은 그 뒤에 파일을 놓는다.
        app.awaitResult()
        assertThat(app.files.held).isEmpty()
        assertThat(File(uri).exists()).isTrue()
    }

    @Test
    fun `어느 모델의 크기도 아니면 이름을 돌려주고 손대지 않는다`() = runBlocking<Unit> {
        val unknown = app.manager.installFiles(listOf(picked("사진.jpg", ByteArray(10)), "/없는/파일"))
        assertThat(unknown).containsExactly("사진.jpg", "파일").inOrder()
        assertThat(app.await { true }.activity).isNull()
    }

    @Test
    fun `쓰지 않는 모델의 파일은 설치하지 않고, 전에 설치한 것도 엔진에 내주지 않는다`() = runBlocking<Unit> {
        TestApp(folder.newFolder("f16"), spec(bytes, ModelId.ASR_F16)).use { f16 ->
            val uri = picked("f16.gguf", bytes)
            assertThat(f16.manager.installFiles(listOf(uri))).containsExactly("f16.gguf")
            // 앱을 업데이트하기 전에 맡긴 설치가 이제 끝난 경우.
            f16.jobs.start(InstallRequest.LocalFile(ModelId.ASR_F16, uri))
            f16.awaitInstalled()
            assertThat(f16.manager.available(ModelTask.TRANSCRIPTION).first()).isEmpty()
        }
    }

    @Test
    fun `이 휴대폰에서 쓸 수 없게 된 모델은 받던 것을 거두고, 설치한 것은 엔진에 내주지 않지만 지울 수 있다`() = runBlocking<Unit> {
        val uri = picked("a.gguf", bytes)
        app.manager.installFiles(listOf(uri))
        app.awaitInstalled()
        app.awaitResult()
        assertThat(app.manager.available(ModelTask.TRANSCRIPTION).first()).hasSize(1)

        app.jobs.scheduled[ModelId.ASR_Q8] = InstallRequest.Download(ModelId.ASR_Q8, wifiOnly = true)
        app.catalog = ModelCatalog(listOf(spec(bytes).copy(isUsable = false)))
        app.restart()
        val status = app.await { true }
        assertThat(status.request).isNull()
        assertThat(app.jobs.scheduled).isEmpty()
        assertThat(status.isMissing).isFalse()
        assertThat(app.manager.available(ModelTask.TRANSCRIPTION).first()).isEmpty()
        assertThat(app.manager.installFiles(listOf(uri))).containsExactly("a.gguf")
        app.manager.remove(ModelId.ASR_Q8)
        assertThat(app.await { it.installed == null }.isMissing).isFalse()
    }

    @Test
    fun `크기만 같은 다른 파일은 앞에서 알아채고 멈춘다`() = runBlocking<Unit> {
        app.manager.installFiles(listOf(picked("other.gguf", modelBytes(seed = 9))))
        assertThat(app.awaitProblem()).isEqualTo(InstallProblem(Kind.WRONG_FILE))
        assertThat(app.manager.find(ModelId.ASR_Q8)).isNull()
    }

    @Test
    fun `일부가 깨진 파일은 맞는 블록을 남기고, 다른 사본으로 나머지를 채운다`() = runBlocking<Unit> {
        app.manager.installFiles(listOf(picked("a.gguf", bytes.flipped(3).flipped(BLOCK * 8))))
        assertThat(app.awaitProblem()).isEqualTo(InstallProblem(Kind.FILE_DAMAGED, 2))
        assertThat(app.await { true }.activity?.doneBytes).isEqualTo(bytes.size - BLOCK * 2L)
        // 두 번째 사본은 다른 자리가 깨졌다. 모자란 두 블록은 맞으므로 설치된다.
        app.manager.installFiles(listOf(picked("b.gguf", bytes.flipped(BLOCK * 4))))
        assertThat(app.awaitInstalled().file.readBytes()).isEqualTo(bytes)
    }

    @Test
    fun `앱이 죽었다 떠도 같은 파일에서 이어 간다`() = runBlocking<Unit> {
        val uri = picked("a.gguf", bytes)
        app.jobs.scheduled[ModelId.ASR_Q8] = InstallRequest.LocalFile(ModelId.ASR_Q8, uri)
        app.restart()
        app.await { it.activity is InstallActivity.Waiting }
        app.jobs.execute(app.jobs.scheduled.getValue(ModelId.ASR_Q8))
        app.awaitInstalled()
        Unit
    }

    @Test
    fun `읽던 파일이 사라지면 까닭을 알린다`() = runBlocking<Unit> {
        app.await { true }
        app.jobs.start(InstallRequest.LocalFile(ModelId.ASR_Q8, "/없는/파일"))
        assertThat(app.awaitProblem()).isEqualTo(InstallProblem(Kind.FILE_UNREADABLE))
    }
}
