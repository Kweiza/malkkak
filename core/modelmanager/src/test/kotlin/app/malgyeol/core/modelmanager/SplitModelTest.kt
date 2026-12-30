package app.malgyeol.core.modelmanager

import app.malgyeol.core.modelmanager.InstallProblem.Kind
import app.malgyeol.core.modelmanager.catalog.ModelCatalog
import app.malgyeol.core.modelmanager.catalog.ModelId
import app.malgyeol.core.modelmanager.catalog.ModelTask
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 엔진이 여러 파일로 읽는 모델. 고르는 파일은 이어 붙인 것 하나이고, 설치하면서 나눈다. */
class SplitModelTest {
    @get:Rule val folder = TemporaryFolder()

    private val bytes = modelBytes(seed = 3)
    private val spec = splitSpec(bytes)
    private val server = ModelServer(bytes)
    private val app by lazy { TestApp(folder.newFolder("app"), spec, origin = server.origin) }

    @After
    fun tearDown() {
        app.close()
        server.close()
    }

    private fun picked(name: String, content: ByteArray): String = File(folder.root, name).apply { writeBytes(content) }.path

    private suspend fun install(content: ByteArray = bytes): InstalledModel {
        assertThat(app.manager.installFiles(listOf(picked("묶음.bin", content)))).isEmpty()
        assertThat(app.awaitResult()).isEqualTo(InstallResult.Installed)
        return app.awaitInstalled()
    }

    /** 이어 붙이면 고른 파일이고, 파일마다 정한 크기다. 다른 것은 없다. */
    private fun assertSplit(place: File) {
        assertThat(place.list()!!.toList()).containsExactlyElementsIn(spec.parts.map { it.name })
        assertThat(spec.parts.map { File(place, it.name).length() }).isEqualTo(spec.parts.map { it.size })
        assertThat(spec.parts.map { File(place, it.name).readBytes() }.reduce(ByteArray::plus)).isEqualTo(bytes)
    }

    @Test
    fun `고른 파일 하나를 엔진이 읽는 파일들로 나눠 설치하고, 폴더를 내준다`() = runBlocking<Unit> {
        val model = install()
        assertSplit(model.file)
        assertThat(model.sizeBytes).isEqualTo(bytes.size)
        assertThat(app.manager.available(ModelTask.NPU_ENCODER).first()).containsExactly(model)
        assertThat(app.manager.available(ModelTask.TRANSCRIPTION).first()).isEmpty()
        app.restart()
        assertThat(app.awaitInstalled()).isEqualTo(model)
        // 없어도 되는 모델이라 없다고 알리지 않는다.
        app.manager.remove(ModelId.NPU_ENCODER)
        assertThat(app.await { it.installed == null && it.activity == null }.isMissing).isFalse()
        assertThat(app.root.walk().filter(File::isFile).toList()).isEmpty()
    }

    @Test
    fun `받다가 앱이 죽었다 떠도 이어 받아 같은 파일들로 나눠 둔다`() = runBlocking<Unit> {
        // 첫 파일을 지나 둘째 파일의 가운데에서 죽는다.
        server.fault = { index, _ -> if (index == 0) throttleBody(BLOCK * 2L, 200, TimeUnit.MILLISECONDS) }
        app.manager.download(ModelId.NPU_ENCODER, wifiOnly = true)
        app.await { (it.activity as? InstallActivity.Receiving)?.let { now -> now.doneBytes > BLOCK * 3 } == true }
        app.restart()
        app.await { it.activity is InstallActivity.Waiting }
        server.rangeStarts.clear()
        app.jobs.execute(app.jobs.scheduled.getValue(ModelId.NPU_ENCODER))
        assertSplit(app.awaitInstalled().file)
        assertThat(server.rangeStarts.single()).isAtLeast(BLOCK * 3L)
    }

    @Test
    fun `올리기 전에 파일로 설치한 것도 내용이 같으면 새 판이 있다고 하지 않고 다시 받지도 않는다`() = runBlocking<Unit> {
        val model = install()
        app.catalog = ModelCatalog(listOf(spec.copy(repository = "someone/uploaded", revision = "r2")))
        app.restart()
        assertThat(app.await { it.installed != null }.hasUpdate).isFalse()
        app.jobs.execute(InstallRequest.Download(ModelId.NPU_ENCODER, wifiOnly = true))
        assertThat(app.awaitResult()).isEqualTo(InstallResult.Installed)
        assertThat(app.awaitInstalled()).isEqualTo(model)
        assertThat(server.rangeStarts).isEmpty()
    }

    @Test
    fun `어느 파일이든 바뀌거나 없어지면 내주지 않고, 맞는 블록은 살려 다시 채운다`() = runBlocking<Unit> {
        val place = install().file
        for ((part, difference) in spec.parts.flatMap { listOf(it to -1, it to 1) }) {
            val file = File(place, part.name)
            file.setWritable(true)
            val modified = file.lastModified()
            RandomAccessFile(file, "rw").use { it.setLength(part.size + difference) }
            file.setLastModified(modified)
            assertThat(app.manager.find(ModelId.NPU_ENCODER)).isNull()
            app.restart()
            app.await { it.installed == null && it.activity is InstallActivity.Stopped }
            assertSplit(install().file)
        }
        File(place, "part1_ctx.onnx").delete()
        assertThat(app.manager.find(ModelId.NPU_ENCODER)).isNull()
        app.restart()
        app.await { it.installed == null && it.activity is InstallActivity.Stopped }
        assertSplit(install().file)
    }

    @Test
    fun `설치한 뒤 깨진 블록은 확인에서 찾고, 나머지는 그대로 둔 채 그것만 채운다`() = runBlocking<Unit> {
        val model = install()
        val file = File(model.file, "part0_ctx_qnn.bin")
        val modified = file.lastModified()
        file.setWritable(true)
        RandomAccessFile(file, "rw").use { it.seek(BLOCK * 2L); val old = it.read(); it.seek(BLOCK * 2L); it.write(old xor 1) }
        file.setLastModified(modified)
        assertThat(app.manager.find(ModelId.NPU_ENCODER)).isNotNull() // 겉으로는 알 수 없다
        app.manager.verify(ModelId.NPU_ENCODER)
        assertThat(app.awaitProblem()).isEqualTo(InstallProblem(Kind.DAMAGED, 1))
        assertThat(app.await { true }.activity?.doneBytes).isEqualTo(bytes.size - BLOCK.toLong())
        assertSplit(install().file)
    }

    @Test
    fun `일부가 깨진 파일은 맞는 블록을 남기고, 다른 사본으로 나머지를 채운다`() = runBlocking<Unit> {
        app.manager.installFiles(listOf(picked("a.bin", bytes.flipped(3).flipped(BLOCK * 5 + 961))))
        app.awaitResult()
        assertThat(app.awaitProblem()).isEqualTo(InstallProblem(Kind.FILE_DAMAGED, 2))
        assertThat(app.manager.find(ModelId.NPU_ENCODER)).isNull()
        app.restart() // 어느 블록이 맞는지는 디스크에 남아 있다
        app.await { it.activity?.doneBytes == bytes.size - BLOCK * 2L }
        assertSplit(install(bytes.flipped(BLOCK * 3)).file)
    }

    @Test
    fun `이미 설치한 것을 다시 골라도 끝까지 쓸 수 있는 채로 바꿔 놓는다`() = runBlocking<Unit> {
        val first = install()
        val second = install()
        assertSplit(second.file)
        assertThat(second.file).isEqualTo(first.file)
        assertThat(app.find("bundle.bin.part")).isNull()
    }

    @Test
    fun `받다 만 것만 지우면 나눠 둔 것이 모두 사라진다`() = runBlocking<Unit> {
        app.manager.installFiles(listOf(picked("a.bin", bytes.flipped(3))))
        app.awaitProblem()
        assertThat(app.find("bundle.bin.part")!!.isDirectory).isTrue()
        app.manager.discardPartial(ModelId.NPU_ENCODER)
        app.await { it.activity == null }
        assertThat(app.root.walk().filter(File::isFile).toList()).isEmpty()
    }

    @Test
    fun `저장공간은 이어 붙인 크기로 셈한다`() = runBlocking<Unit> {
        app.space.free = 0
        assertThat(app.manager.shortageFor(listOf(ModelId.NPU_ENCODER))).isGreaterThan(bytes.size.toLong())
        app.manager.installFiles(listOf(picked("a.bin", bytes)))
        assertThat(app.awaitProblem().kind).isEqualTo(Kind.NO_SPACE)
        assertThat(app.root.walk().filter(File::isFile).toList()).isEmpty()
    }
}
