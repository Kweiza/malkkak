package app.malgyeol.core.modelmanager

import app.malgyeol.core.common.ROOM_FOR_RECORDING_BYTES
import app.malgyeol.core.common.UrgentWork
import app.malgyeol.core.modelmanager.InstallProblem.Kind
import app.malgyeol.core.modelmanager.catalog.ModelCatalog
import app.malgyeol.core.modelmanager.catalog.ModelId
import app.malgyeol.core.modelmanager.catalog.ModelTask
import app.malgyeol.core.modelmanager.files.ModelStore
import app.malgyeol.core.modelmanager.install.ModelInstaller
import app.malgyeol.core.modelmanager.install.ModelSpace
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import mockwebserver3.SocketEffect
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 로컬 시험 서버에서 받는다. 끊김, 뒤집힌 비트, 모자란 공간, 다른 크기를 실제 HTTP 로 겪는다. */
class DownloadTest {
    @get:Rule val folder = TemporaryFolder()

    private val bytes = modelBytes()
    private val id = ModelId.ASR_Q8
    private val server = ModelServer(bytes)
    private val app by lazy { TestApp(folder.root, spec(bytes), origin = server.origin) }

    @After
    fun tearDown() {
        app.close()
        server.close()
    }

    private fun download() = app.manager.download(id, wifiOnly = true)

    /** 반쯤 보내고 끊은 뒤로는 아예 답하지 않는다. */
    private fun loseConnectionHalfway() {
        server.fault = { index, _ ->
            if (index == 0) onResponseBody(SocketEffect.CloseSocket()) else onResponseStart(SocketEffect.CloseSocket())
        }
    }

    @Test
    fun `받아서 확인한 모델만 경로를 내준다`() = runBlocking<Unit> {
        assertThat(app.manager.find(id)).isNull()
        download()
        val model = app.awaitInstalled()
        assertThat(model.file.readBytes()).isEqualTo(bytes)
        assertThat(app.manager.find(id)).isEqualTo(model)
        assertThat(app.manager.available(ModelTask.TRANSCRIPTION).first()).containsExactly(model)
        assertThat(app.manager.available(ModelTask.DIARIZATION).first()).isEmpty()
        assertThat(server.rangeStarts).containsExactly(0L)
        assertThat(server.userAgents).containsExactly("malgyeol")
        assertThat(app.find("model.gguf.part")).isNull()
    }

    @Test
    fun `응답이 거듭 끊겨도 끊긴 자리부터 이어 받는다`() = runBlocking<Unit> {
        server.fault = { index, _ -> if (index < 4) onResponseBody(SocketEffect.CloseSocket()) }
        download()
        assertThat(app.awaitInstalled().file.readBytes()).isEqualTo(bytes)
        val starts = server.rangeStarts.toList()
        assertThat(starts).hasSize(5)
        assertThat(starts).isInStrictOrder()
    }

    @Test
    fun `서버에 닿지 않으면 기다리는 상태로 두고, 다시 부르면 이어 받는다`() = runBlocking<Unit> {
        loseConnectionHalfway()
        download()
        assertThat(app.awaitResult()).isEqualTo(InstallResult.TryLater)
        assertThat(app.await { it.activity is InstallActivity.Waiting }.activity?.doneBytes).isAtLeast(BLOCK * 4L)

        server.fault = { _, _ -> }
        server.rangeStarts.clear()
        app.jobs.execute(app.jobs.scheduled.getValue(id))
        app.awaitInstalled()
        assertThat(server.rangeStarts.first()).isAtLeast(BLOCK * 4L)
    }

    @Test
    fun `앱이 죽었다 떠도 확인한 블록은 다시 받지 않는다`() = runBlocking<Unit> {
        server.fault = { index, _ -> if (index == 0) throttleBody(BLOCK * 2L, 200, TimeUnit.MILLISECONDS) }
        download()
        app.await { (it.activity as? InstallActivity.Receiving)?.let { now -> now.doneBytes > BLOCK * 3 } == true }
        app.restart()
        // 시스템의 작업 목록에 남아 있으니 기다리는 중으로 되살아난다.
        val restored = app.await { it.activity is InstallActivity.Waiting }
        assertThat(checkNotNull(restored.activity).doneBytes).isAtLeast(BLOCK * 3L)
        server.rangeStarts.clear()
        app.jobs.execute(app.jobs.scheduled.getValue(id))
        assertThat(app.awaitInstalled().file.readBytes()).isEqualTo(bytes)
        assertThat(server.rangeStarts.single()).isAtLeast(BLOCK * 3L)
    }

    @Test
    fun `멈추면 받은 것이 남고, 이어받으면 끝난다`() = runBlocking<Unit> {
        server.fault = { index, _ -> if (index == 0) throttleBody(BLOCK * 2L, 200, TimeUnit.MILLISECONDS) }
        download()
        app.await { (it.activity as? InstallActivity.Receiving)?.let { now -> now.doneBytes > BLOCK * 3 } == true }
        app.manager.pause(id)
        val stopped = app.await { it.activity is InstallActivity.Stopped }.activity as InstallActivity.Stopped
        assertThat(stopped.problem).isNull()
        assertThat(stopped.doneBytes).isGreaterThan(0)
        assertThat(app.manager.find(id)).isNull()
        download()
        assertThat(app.awaitInstalled().file.readBytes()).isEqualTo(bytes)
        assertThat(server.rangeStarts.last()).isGreaterThan(0)
    }

    @Test
    fun `비트가 뒤집힌 블록만 다시 받는다`() = runBlocking<Unit> {
        val bad = bytes.flipped(BLOCK * 5 + 77)
        server.contentFor = { index -> if (index == 0) bad else bytes }
        download()
        assertThat(app.awaitInstalled().file.readBytes()).isEqualTo(bytes)
        assertThat(server.rangeStarts).containsExactly(0L, BLOCK * 5L).inOrder()
    }

    @Test
    fun `서버의 내용이 늘 다르면 그 블록에서 멈추고 앞의 것은 남긴다`() = runBlocking<Unit> {
        server.content = bytes.flipped(BLOCK * 5 + 77)
        download()
        assertThat(app.awaitProblem()).isEqualTo(InstallProblem(Kind.SERVER_MISMATCH))
        assertThat(app.await { true }.activity?.doneBytes).isEqualTo(BLOCK * 5L)
        assertThat(app.manager.find(id)).isNull()
        assertThat(server.rangeStarts).hasSize(3)
    }

    @Test
    fun `크기가 다른 파일은 받지 않는다`() = runBlocking<Unit> {
        for (other in listOf(bytes.copyOf(bytes.size - 1), bytes + 0)) {
            server.content = other
            download()
            assertThat(app.awaitResult()).isEqualTo(InstallResult.Failed(InstallProblem(Kind.SERVER_MISMATCH)))
            assertThat(app.await { true }.activity?.doneBytes).isEqualTo(0)
        }
    }

    @Test
    fun `없는 파일이면 까닭과 함께 멈추고, 다시 떠도 까닭이 남는다`() = runBlocking<Unit> {
        server.fault = { _, _ -> code(404) }
        download()
        assertThat(app.awaitProblem()).isEqualTo(InstallProblem(Kind.SERVER_REFUSED, 404))
        assertThat(server.rangeStarts).hasSize(1)
        app.restart()
        assertThat(app.awaitProblem()).isEqualTo(InstallProblem(Kind.SERVER_REFUSED, 404))
    }

    @Test
    fun `잠깐 바쁜 서버는 다시 부른다`() = runBlocking<Unit> {
        server.fault = { index, _ -> if (index < 2) code(if (index == 0) 503 else 429) }
        download()
        app.awaitInstalled()
        assertThat(server.rangeStarts).hasSize(3)
    }

    @Test
    fun `저장공간이 모자라면 청하기 전에 얼마가 모자란지 알린다`() = runBlocking<Unit> {
        app.space.free = ROOM_FOR_RECORDING_BYTES + bytes.size - 100
        download()
        assertThat(app.awaitProblem()).isEqualTo(InstallProblem(Kind.NO_SPACE, 100))
        assertThat(server.rangeStarts).isEmpty()
        app.space.free += 100
        download()
        app.awaitInstalled()
    }

    /** 꽉 찬 저장소처럼 새 파일을 만들 수 없게 한다. */
    private fun <T> withoutWriting(directory: File, action: () -> T): T {
        check(directory.setWritable(false))
        return try {
            action()
        } finally {
            directory.setWritable(true)
        }
    }

    @Test
    fun `작은 기록조차 쓸 자리가 없어도 튕기지 않고 얼마가 모자란지 알린다`() = runBlocking<Unit> {
        app.space.free = 0
        withoutWriting(folder.root) {
            download()
            runBlocking { assertThat(app.awaitProblem()).isEqualTo(InstallProblem(Kind.NO_SPACE, ROOM_FOR_RECORDING_BYTES + bytes.size)) }
        }
        assertThat(server.rangeStarts).isEmpty()
        app.space.free = Long.MAX_VALUE / 2
        download()
        app.awaitInstalled()
    }

    @Test
    fun `저장소에 쓰지 못하면 튕기지 않고 알린다`() = runBlocking<Unit> {
        withoutWriting(folder.root) {
            download()
            runBlocking { assertThat(app.awaitProblem().kind).isEqualTo(Kind.STORAGE_FAILED) }
        }
        download()
        app.awaitInstalled()
    }

    @Test
    fun `멈춘 까닭을 적지 못해도 화면에는 알린다`() = runBlocking<Unit> {
        server.fault = { _, _ ->
            app.find("model.gguf.part")!!.parentFile!!.setWritable(false)
            code(404)
        }
        download()
        assertThat(app.awaitProblem()).isEqualTo(InstallProblem(Kind.SERVER_REFUSED, 404))
        app.find("model.gguf.part")!!.parentFile!!.setWritable(true)
    }

    @Test
    fun `확인하다 읽지 못하면 튕기지 않고 모델을 거둔다`() = runBlocking<Unit> {
        download()
        val model = app.awaitInstalled()
        model.file.setReadable(false)
        app.manager.verify(id)
        assertThat(app.awaitProblem().kind).isEqualTo(Kind.STORAGE_FAILED)
        assertThat(app.manager.find(id)).isNull()
        app.find("model.gguf.part")!!.setReadable(true)
        server.rangeStarts.clear()
        download()
        app.awaitInstalled()
        assertThat(server.rangeStarts).isEmpty()
    }

    @Test
    fun `확인이 끝난 것을 보자마자 다시 맡겨도 지나간 결과로 끝나지 않는다`() = runBlocking<Unit> {
        LateDispatcher().use { late ->
            TestApp(folder.newFolder("late"), spec(bytes), origin = server.origin, io = late).use { app ->
                repeat(10) {
                    app.manager.download(id, wifiOnly = true)
                    assertThat(app.awaitResult()).isEqualTo(InstallResult.Installed)
                    app.awaitInstalled().file.setReadable(false)
                    app.manager.verify(id)
                    app.awaitProblem()
                    app.find("model.gguf.part")!!.setReadable(true)
                }
            }
        }
    }

    @Test
    fun `적은 뒤 디스크에서 사라진 블록은 마지막 확인에서 찾아 그것만 다시 받는다`() = runBlocking<Unit> {
        loseConnectionHalfway()
        download()
        assertThat(app.awaitResult()).isEqualTo(InstallResult.TryLater)
        // 전원이 끊겨 기록은 남고 내용은 사라진 경우.
        RandomAccessFile(app.find("model.gguf.part"), "rw").use { it.seek(BLOCK * 2L); it.write(ByteArray(BLOCK)) }
        server.fault = { _, _ -> }
        server.rangeStarts.clear()
        app.jobs.execute(app.jobs.scheduled.getValue(id))
        assertThat(app.awaitInstalled().file.readBytes()).isEqualTo(bytes)
        assertThat(server.rangeStarts).hasSize(2)
        assertThat(server.rangeStarts.last()).isEqualTo(BLOCK * 2L)
    }

    @Test
    fun `받은 블록의 기록을 잃어도 받은 것을 버리지 않는다`() = runBlocking<Unit> {
        loseConnectionHalfway()
        download()
        assertThat(app.awaitResult()).isEqualTo(InstallResult.TryLater)
        app.find("model.gguf.blocks")!!.delete()
        server.fault = { _, _ -> }
        server.rangeStarts.clear()
        app.jobs.execute(app.jobs.scheduled.getValue(id))
        app.awaitInstalled()
        assertThat(server.rangeStarts.single()).isAtLeast(BLOCK * 4L)
    }

    @Test
    fun `설치한 뒤 깨진 블록은 확인에서 찾아 거두고 그것만 다시 받는다`() = runBlocking<Unit> {
        download()
        val model = app.awaitInstalled()
        val modified = model.file.lastModified()
        model.file.setWritable(true)
        RandomAccessFile(model.file, "rw").use { it.seek(BLOCK * 7L + 5); it.write(bytes[BLOCK * 7 + 5].toInt() xor 1) }
        model.file.setLastModified(modified)
        // 크기와 시각이 같으면 겉으로는 알 수 없다. 모두 다시 읽어야 드러난다.
        assertThat(app.manager.find(id)).isNotNull()

        app.manager.verify(id)
        assertThat(app.awaitProblem()).isEqualTo(InstallProblem(Kind.DAMAGED, 1))
        assertThat(app.manager.find(id)).isNull()
        assertThat(app.manager.available(ModelTask.TRANSCRIPTION).first()).isEmpty()

        server.rangeStarts.clear()
        download()
        assertThat(app.awaitInstalled().file.readBytes()).isEqualTo(bytes)
        assertThat(server.rangeStarts).containsExactly(BLOCK * 7L)
    }

    @Test
    fun `설치한 뒤 바뀐 파일은 내주지 않고, 맞는 블록은 살린다`() = runBlocking<Unit> {
        download()
        val model = app.awaitInstalled()
        model.file.setWritable(true)
        model.file.writeBytes(bytes.copyOf(BLOCK * 6))
        assertThat(app.manager.find(id)).isNull()
        app.restart()
        app.await { it.installed == null && it.activity is InstallActivity.Stopped }
        server.rangeStarts.clear()
        download()
        assertThat(app.awaitInstalled().file.readBytes()).isEqualTo(bytes)
        assertThat(server.rangeStarts).containsExactly(BLOCK * 6L)
    }

    @Test
    fun `새 판을 받는 동안 옛 판을 쓰고, 다 되면 바꾼다`() = runBlocking<Unit> {
        download()
        val old = app.awaitInstalled()
        val newBytes = modelBytes(seed = 2)
        app.catalog = ModelCatalog(listOf(spec(newBytes, revision = "r2")))
        app.restart()
        assertThat(app.await { it.hasUpdate }.installed).isEqualTo(old)

        server.content = newBytes
        server.fault = { index, _ -> if (index == 1) throttleBody(BLOCK * 2L, 200, TimeUnit.MILLISECONDS) }
        download()
        app.await { it.activity is InstallActivity.Receiving }
        assertThat(app.manager.find(id)).isEqualTo(old)
        assertThat(old.file.readBytes()).isEqualTo(bytes)

        val new = app.awaitInstalled()
        assertThat(new.revision).isEqualTo("r2")
        assertThat(new.file.readBytes()).isEqualTo(newBytes)
        assertThat(old.file.exists()).isFalse()
    }

    @Test
    fun `지우면 아무것도 남지 않는다`() = runBlocking<Unit> {
        download()
        app.awaitInstalled()
        app.manager.remove(id)
        app.await { it.installed == null && it.activity == null }
        assertThat(app.root.walk().filter { it.isFile }.toList()).isEmpty()
        assertThat(app.manager.find(id)).isNull()
    }

    @Test
    fun `받다 만 것을 지우면 옛 판은 남는다`() = runBlocking<Unit> {
        download()
        val old = app.awaitInstalled()
        app.catalog = ModelCatalog(listOf(spec(modelBytes(seed = 2), revision = "r2")))
        app.restart()
        server.content = bytes // 새 판과 다른 내용이라 도중에 멈춘다
        download()
        app.awaitProblem()
        app.manager.discardPartial(id)
        app.await { it.activity == null }
        assertThat(app.manager.find(id)).isEqualTo(old)
        assertThat(app.find("model.gguf.part")).isNull()
    }

    private fun twoModels() = TestApp(folder.root, spec(bytes), spec(bytes, ModelId.DIARIZATION), origin = server.origin)

    private fun slowDownFirst() {
        server.fault = { index, _ -> if (index == 0) throttleBody(BLOCK * 2L, 200, TimeUnit.MILLISECONDS) }
    }

    /** 첫 응답은 반쯤부터 몹시 느려지고, 진행률은 받을 때마다 온다. */
    private fun TestApp.crawlAfterHalf() {
        server.crawlAfterHalf()
        val ticks = AtomicLong()
        nanoTime = { ticks.addAndGet(1_000_000_000) }
    }

    private suspend fun TestApp.awaitReceiving() = await { (it.activity as? InstallActivity.Receiving)?.let { now -> now.doneBytes > BLOCK * 3 } == true }

    @Test
    fun `두 모델을 함께 맡기면 하나를 다 받은 뒤에 다음 것을 받는다`() = runBlocking<Unit> {
        twoModels().use { app ->
            slowDownFirst()
            app.manager.download(id, wifiOnly = false)
            app.awaitReceiving()
            app.manager.download(ModelId.DIARIZATION, wifiOnly = false)
            app.await(ModelId.DIARIZATION) { (it.activity as? InstallActivity.Waiting)?.why == InstallActivity.Waiting.Why.TURN }
            assertThat(server.rangeStarts).containsExactly(0L)
            app.awaitInstalled(id)
            app.awaitInstalled(ModelId.DIARIZATION)
            assertThat(server.rangeStarts).containsExactly(0L, 0L)
        }
    }

    @Test
    fun `없어도 되는 모델을 받는 중에 있어야 하는 모델을 맡기면 비켜 주고, 다 받으면 받은 데서 이어 간다`() = runBlocking<Unit> {
        TestApp(folder.root, splitSpec(bytes), spec(bytes), spec(bytes, ModelId.DIARIZATION), origin = server.origin).use { app ->
            app.crawlAfterHalf()
            val crawl = server.fault
            // 비켜 준 동안이 눈에 보이게 끼어든 것도 천천히 준다.
            server.fault = { index, start ->
                if (index == 1) throttleBody(BLOCK * 2L, 200, TimeUnit.MILLISECONDS) else crawl(index, start)
            }
            app.manager.download(ModelId.NPU_ENCODER, wifiOnly = false)
            app.awaitReceiving()
            app.manager.download(id, wifiOnly = false)
            app.manager.download(ModelId.DIARIZATION, wifiOnly = false)
            app.await(ModelId.NPU_ENCODER) { (it.activity as? InstallActivity.Waiting)?.why == InstallActivity.Waiting.Why.TURN }
            val encoder = app.awaitInstalled(ModelId.NPU_ENCODER)
            app.awaitInstalled(id)
            app.awaitInstalled(ModelId.DIARIZATION)
            assertThat(encoder.file.list()).hasLength(3)
            // 비켜 준 것은 나머지 둘을 다 받은 뒤에야 다시 청한다.
            assertThat(server.rangeStarts.take(3)).containsExactly(0L, 0L, 0L)
            assertThat(server.rangeStarts.last()).isAtLeast(BLOCK * 3L)
            assertThat(server.rangeStarts).hasSize(4)
        }
    }

    @Test
    fun `설치를 마친 모델의 작업이 다시 불려도 받지 않는다`() = runBlocking<Unit> {
        download()
        val model = app.awaitInstalled()
        app.awaitResult()
        app.jobs.execute(InstallRequest.Download(id, wifiOnly = true))
        assertThat(app.awaitResult()).isEqualTo(InstallResult.Installed)
        assertThat(app.awaitInstalled()).isEqualTo(model)
        assertThat(server.rangeStarts).hasSize(1)
    }

    @Test
    fun `차례를 기다리다 멈추면 다른 모델은 그대로 받고, 이어받을 수 있다`() = runBlocking<Unit> {
        twoModels().use { app ->
            slowDownFirst()
            app.manager.download(id, wifiOnly = false)
            app.awaitReceiving()
            app.manager.download(ModelId.DIARIZATION, wifiOnly = false)
            app.await(ModelId.DIARIZATION) { (it.activity as? InstallActivity.Waiting)?.why == InstallActivity.Waiting.Why.TURN }
            app.manager.pause(ModelId.DIARIZATION)
            app.await(ModelId.DIARIZATION) { !it.isInProgress && it.request == null }
            app.awaitInstalled(id)
            assertThat(server.rangeStarts).hasSize(1)
            app.manager.download(ModelId.DIARIZATION, wifiOnly = false)
            app.awaitInstalled(ModelId.DIARIZATION)
        }
    }

    @Test
    fun `받는 중에 연결을 바꾸면 받은 데서 이어 가고, 같은 연결이면 끊지 않는다`() = runBlocking<Unit> {
        app.crawlAfterHalf()
        download()
        assertThat(app.awaitReceiving().request).isEqualTo(InstallRequest.Download(id, wifiOnly = true))
        download()
        app.manager.download(id, wifiOnly = false)
        app.await { it.request == InstallRequest.Download(id, wifiOnly = false) }
        assertThat(app.jobs.calls).containsExactly(InstallRequest.Download(id, true), InstallRequest.Download(id, false)).inOrder()
        assertThat(app.awaitInstalled().file.readBytes()).isEqualTo(bytes)
        assertThat(server.rangeStarts).hasSize(2)
        assertThat(server.rangeStarts.last()).isAtLeast(BLOCK * 3L)
    }

    @Test
    fun `누른 차례대로 듣는다`() = runBlocking<Unit> {
        repeat(20) {
            download()
            app.manager.pause(id)
        }
        app.manager.download(id, wifiOnly = false)
        app.awaitInstalled()
        val pressed = List(20) { listOf(InstallRequest.Download(id, wifiOnly = true), null) }.flatten() + InstallRequest.Download(id, wifiOnly = false)
        assertThat(app.jobs.calls).containsExactlyElementsIn(pressed).inOrder()
    }

    @Test
    fun `목록을 다 읽는 순간에 누른 것도 먼저 누른 것을 앞지르지 않는다`() {
        val io = HandDispatcher()
        val calls = mutableListOf<InstallRequest?>()
        val jobs = object : InstallJobs {
            override fun start(request: InstallRequest) = calls.add(request)
            override fun cancel(id: ModelId) { calls += null }
            override fun scheduled(id: ModelId) = null
        }
        val store = ModelStore(folder.root)
        val urgent = UrgentWork(MutableStateFlow(false))
        val manager = ModelManager(
            ModelCatalog(listOf(spec(bytes))), store, ModelInstaller(store, FakeSpace(), urgent), FakeSpace(), FakeFiles(), jobs,
            server.origin, urgent, CoroutineScope(Job()), io,
        )
        manager.download(id, wifiOnly = true)
        io.runAllButFirst() // 목록을 읽는 일만 남긴다.
        manager.pause(id)
        io.runAll()
        assertThat(calls).containsExactly(InstallRequest.Download(id, wifiOnly = true), null).inOrder()
    }

    @Test
    fun `연결을 바꿨다가 바로 되돌리면 마지막에 누른 것을 따른다`() = runBlocking<Unit> {
        app.crawlAfterHalf()
        download()
        app.awaitReceiving()
        app.manager.download(id, wifiOnly = false)
        download()
        app.manager.download(id, wifiOnly = false)
        download()
        app.awaitInstalled()
        assertThat(app.jobs.calls.last()).isEqualTo(InstallRequest.Download(id, wifiOnly = true))
    }

    @Test
    fun `공간을 재는 것은 자리를 옮기고 있는 파일을 건드리지 않는다`() = runBlocking<Unit> {
        download()
        val file = app.awaitInstalled().file
        // 설치기가 이름을 바꾸고 증서를 쓰기 직전.
        File(file.parentFile, "receipt.json").delete()
        app.space.free = 0
        assertThat(app.manager.shortageFor(listOf(id))).isEqualTo(0)
        assertThat(file.exists()).isTrue()
    }

    @Test
    fun `앱이 다시 떠도 어느 연결로 받기로 했는지 안다`() = runBlocking<Unit> {
        loseConnectionHalfway()
        app.manager.download(id, wifiOnly = false)
        app.awaitResult()
        // 연결이 없어 못 받는 것과 받다가 끊겨 쉬는 것을 화면이 가려 말한다.
        app.await { (it.activity as? InstallActivity.Waiting)?.why == InstallActivity.Waiting.Why.RETRY }
        app.restart()
        val restored = app.await { it.activity is InstallActivity.Waiting }
        assertThat(restored.request).isEqualTo(InstallRequest.Download(id, wifiOnly = false))
        assertThat(restored.isInProgress).isTrue()
        assertThat(restored.remainingBytes).isEqualTo(bytes.size - checkNotNull(restored.activity).doneBytes)
    }

    @Test
    fun `모자란 공간은 함께 받을 모델을 모두 셈하고, 설치했거나 잡아 둔 자리는 뺀다`() = runBlocking<Unit> {
        twoModels().use { app ->
            val both = listOf(id, ModelId.DIARIZATION)
            app.space.free = ROOM_FOR_RECORDING_BYTES + bytes.size
            assertThat(app.manager.shortageFor(listOf(id))).isEqualTo(0)
            assertThat(app.manager.shortageFor(both)).isEqualTo(bytes.size)

            app.manager.download(id, wifiOnly = false)
            assertThat(app.awaitInstalled(id).sizeBytes).isEqualTo(bytes.size)
            assertThat(app.manager.shortageFor(both)).isEqualTo(0)

            // 받기 시작할 때 파일의 자리를 모두 잡는다. 멈춰 둔 것을 이어받는 데는 자리가 더 들지 않는다.
            loseConnectionHalfway()
            server.rangeStarts.clear()
            app.manager.download(ModelId.DIARIZATION, wifiOnly = false)
            app.await(ModelId.DIARIZATION) { it.activity is InstallActivity.Waiting && it.activity.doneBytes > 0 }
            app.space.free = 0
            assertThat(app.manager.shortageFor(both)).isEqualTo(0)
        }
    }
}
