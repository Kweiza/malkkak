package app.malgyeol.core.modelmanager

import app.malgyeol.core.modelmanager.InstallActivity.Waiting.Why
import app.malgyeol.core.modelmanager.InstallProblem.Kind
import app.malgyeol.core.modelmanager.catalog.ModelCatalog
import app.malgyeol.core.modelmanager.catalog.ModelId
import app.malgyeol.core.modelmanager.catalog.ModelTask
import app.malgyeol.core.modelmanager.install.untilUrgent
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 녹음처럼 급한 일이 있는 동안 모델 파일을 읽지 않는다. */
class YieldingTest {
    @get:Rule val folder = TemporaryFolder()

    private val bytes = modelBytes()
    private val id = ModelId.ASR_Q8
    private val server = ModelServer(bytes)
    private val app by lazy { TestApp(folder.newFolder("app"), spec(bytes), origin = server.origin) }

    @After
    fun tearDown() {
        app.close()
        server.close()
    }

    private val ModelStatus.isCheckHeld get() = (activity as? InstallActivity.Verifying)?.isYielding == true

    private fun TestApp.download(id: ModelId = this@YieldingTest.id) = manager.download(id, wifiOnly = true)

    /**
     * 읽는 도중 [condition] 이 되는 바로 그때 급한 일을 시작한다. 진행률을 알리는 자리가 읽는 스레드라, 그 뒤로는 천천히 읽게 된다.
     *
     * @return 급한 일을 시작한 뒤에 진행률을 알리려 한 횟수. 그만 읽지 않으면 남은 블록 수만큼 는다
     */
    private fun TestApp.interruptWhen(condition: (InstallActivity) -> Boolean): AtomicInteger {
        val reportsAfter = AtomicInteger()
        val ticks = AtomicLong()
        val hasStarted = AtomicBoolean()
        nanoTime = {
            val now = manager.statuses.value?.single()?.activity
            if (!hasStarted.get() && now != null && condition(now)) {
                hasStarted.set(true)
                isUrgent.value = true
            }
            if (isUrgent.value) {
                reportsAfter.incrementAndGet()
                Thread.sleep(100)
            }
            ticks.addAndGet(1_000_000_000)
        }
        return reportsAfter
    }

    /** 설치한 파일의 한 비트를 뒤집는다. 크기와 시각이 그대로라 다시 읽어야만 드러난다. */
    private fun damage(file: File, at: Long) {
        val modified = file.lastModified()
        file.setWritable(true)
        RandomAccessFile(file, "rw").use {
            it.seek(at)
            val old = it.read()
            it.seek(at)
            it.write(old xor 1)
        }
        file.setLastModified(modified)
    }

    private suspend fun installThenDamage(at: Long = BLOCK * 7L + 5): InstalledModel {
        app.download()
        val model = app.awaitInstalled()
        app.awaitResult()
        damage(model.file, at)
        return model
    }

    // ---- 받은 뒤의 확인 ----

    @Test
    fun `급한 일이 있으면 받기만 하고, 확인은 끝난 뒤에 한다`() = runBlocking<Unit> {
        app.isUrgent.value = true
        app.download()
        val held = app.await { it.isCheckHeld }
        // 확인하지 않은 것은 설치된 것도, 상한 것도 아니다.
        assertThat(held.installed).isNull()
        assertThat(app.manager.find(id)).isNull()
        assertThat(held.isInProgress).isTrue()
        assertThat(held.remainingBytes).isEqualTo(0)
        assertThat(app.find("receipt.json")).isNull()
        // 몇 시간을 기다릴 수도 있는 일에 시스템의 작업을 쥐고 있지 않는다. 연결이 끊겨도 확인은 한다.
        assertThat(app.awaitResult()).isEqualTo(InstallResult.Postponed)
        assertThat(app.await { it.request == null }.isCheckHeld).isTrue()

        app.isUrgent.value = false
        assertThat(app.awaitInstalled().file.readBytes()).isEqualTo(bytes)
        assertThat(server.rangeStarts).containsExactly(0L)
    }

    @Test
    fun `확인하는 도중에 급한 일이 생기면 멈췄다가 다시 확인한다`() = runBlocking<Unit> {
        val reportsAfter = app.interruptWhen { it is InstallActivity.Verifying && it.doneBytes > BLOCK }
        app.download()
        app.await { it.isCheckHeld }
        assertThat(reportsAfter.get()).isAtMost(5)
        assertThat(app.manager.find(id)).isNull()
        app.isUrgent.value = false
        app.awaitInstalled()
        assertThat(server.rangeStarts).containsExactly(0L)
    }

    @Test
    fun `확인을 미루는 동안 앱이 죽어도 확인한 뒤에만 내준다`() = runBlocking<Unit> {
        app.isUrgent.value = true
        app.download()
        app.await { it.isCheckHeld }
        // 전원이 끊겨 기록은 남고 내용은 사라진 블록. 마지막 확인만이 찾는다.
        RandomAccessFile(app.find("model.gguf.part"), "rw").use { it.seek(BLOCK * 2L); it.write(ByteArray(BLOCK)) }
        app.awaitResult()
        app.restart()
        assertThat(app.await { it.isCheckHeld }.installed).isNull()
        app.isUrgent.value = false
        assertThat(app.awaitProblem()).isEqualTo(InstallProblem(Kind.DAMAGED, 1))
        assertThat(app.manager.find(id)).isNull()
        app.download()
        assertThat(app.awaitInstalled().file.readBytes()).isEqualTo(bytes)
        assertThat(server.rangeStarts).containsExactly(0L, BLOCK * 2L)
    }

    @Test
    fun `확인을 기다리는 모델을 다시 맡겨도 받거나 곧 시작한다고 하지 않는다`() = runBlocking<Unit> {
        app.isUrgent.value = true
        app.download()
        app.await { it.isCheckHeld }
        app.awaitResult()
        app.download()
        app.manager.installFiles(listOf(folder.newFile("a.gguf").apply { writeBytes(bytes) }.path))
        assertThat(app.awaitResult()).isEqualTo(InstallResult.Postponed)
        assertThat(app.await { it.request == null }.isCheckHeld).isTrue()
        assertThat(app.jobs.calls.map { it!!::class }).containsExactly(InstallRequest.Download::class, InstallRequest.LocalFile::class).inOrder()
        app.isUrgent.value = false
        app.awaitInstalled()
        assertThat(server.rangeStarts).containsExactly(0L)
    }

    @Test
    fun `확인이 끝난 모델은 내려받기 작업이 남아 있어도 기다린다고 하지 않는다`() = runBlocking<Unit> {
        app.download()
        app.awaitInstalled()
        app.awaitResult()
        app.jobs.scheduled[id] = InstallRequest.Download(id, wifiOnly = true)
        app.restart()
        val status = app.await { true }
        assertThat(status.installed).isNotNull()
        assertThat(status.isInProgress).isFalse()
    }

    @Test
    fun `확인하는 사이에 거둬진 파일 설치가 나중에 다시 떠도 또 옮기지 않는다`() = runBlocking<Unit> {
        val picked = folder.newFile("a.gguf").apply { writeBytes(bytes) }
        app.manager.installFiles(listOf(picked.path))
        val model = app.awaitInstalled()
        app.awaitResult()
        // 그사이에 원본을 지웠다. 다시 옮기려 들면 멀쩡한 모델에 「읽을 수 없는 파일」이라는 문제가 붙는다.
        picked.delete()
        app.files.hold(picked.path)
        app.jobs.execute(InstallRequest.LocalFile(id, picked.path))
        assertThat(app.awaitResult()).isEqualTo(InstallResult.Installed)
        assertThat(app.await { true }.activity).isNull()
        assertThat(app.manager.find(id)).isEqualTo(model)
        assertThat(app.files.held).isEmpty()
    }

    @Test
    fun `급한 일이 생긴 순간에 이미 끝낸 일은 하지 않은 것으로 치지 않는다`() = runBlocking<Unit> {
        val isUrgent = MutableStateFlow(false)
        val result = untilUrgent(isUrgent) {
            isUrgent.value = true
            withContext(NonCancellable) { delay(50) }
            "끝"
        }
        assertThat(result).isEqualTo("끝")
    }

    @Test
    fun `다 모은 뒤에 앱이 죽었으면 작업이 다시 불리기를 기다리지 않고 확인한다`() = runBlocking<Unit> {
        app.isUrgent.value = true
        app.download()
        app.await { it.isCheckHeld }
        app.awaitResult()
        // Wi-Fi 를 기다리는 작업이 남아 있다. 확인에는 연결이 필요 없다.
        app.jobs.scheduled[id] = InstallRequest.Download(id, wifiOnly = true)
        app.restart()
        app.isUrgent.value = false
        app.await { it.installed != null }
        assertThat(server.rangeStarts).containsExactly(0L)
    }

    @Test
    fun `확인을 미루는 모델은 차례를 쥐고 있지 않아, 다음 모델을 받는다`() = runBlocking<Unit> {
        TestApp(folder.newFolder("two"), spec(bytes), spec(bytes, ModelId.DIARIZATION), origin = server.origin).use { app ->
            app.isUrgent.value = true
            app.download(id)
            app.await(id) { it.isCheckHeld }
            app.download(ModelId.DIARIZATION)
            app.await(ModelId.DIARIZATION) { it.isCheckHeld }
            app.isUrgent.value = false
            app.awaitInstalled(id)
            app.awaitInstalled(ModelId.DIARIZATION)
        }
    }

    @Test
    fun `다 모은 것은 멈추라고 해도 멈춘 채로 남지 않고, 저절로 확인한다`() = runBlocking<Unit> {
        app.isUrgent.value = true
        app.download()
        app.await { it.isCheckHeld }
        app.manager.pause(id)
        assertThat(app.await { it.request == null }.isCheckHeld).isTrue()
        app.isUrgent.value = false
        app.awaitInstalled()
        assertThat(server.rangeStarts).containsExactly(0L)
    }

    @Test
    fun `확인을 미루는 동안 받은 것을 지울 수 있고, 지운 것은 돌아오지 않는다`() = runBlocking<Unit> {
        app.isUrgent.value = true
        app.download()
        app.await { it.isCheckHeld }
        app.manager.discardPartial(id)
        app.await { it.activity == null }
        app.isUrgent.value = false
        assertThat(app.find("model.gguf.part")).isNull()
        assertThat(withTimeoutOrNull(300) { app.await { it.activity != null || it.installed != null } }).isNull()
    }

    @Test
    fun `기록을 잃은 파일을 다시 세는 일도 비켜 주고, 세기 전에는 받지 않는다`() = runBlocking<Unit> {
        val model = installThenDamage(BLOCK * 4L)
        // 증서와 어긋난 파일은 기록 없이 받는 중인 것으로 돌아간다.
        model.file.setLastModified(1_000)
        app.restart()
        app.await { it.activity is InstallActivity.Stopped }
        server.rangeStarts.clear()
        app.isUrgent.value = true
        app.download()
        app.await { it.isCheckHeld }
        assertThat(server.rangeStarts).isEmpty()
        app.isUrgent.value = false
        // 나머지는 온전한 채로 남아, 그 블록만 받으면 된다.
        assertThat(app.awaitProblem()).isEqualTo(InstallProblem(Kind.DAMAGED, 1))
        app.download()
        assertThat(app.awaitInstalled().file.readBytes()).isEqualTo(bytes)
        assertThat(server.rangeStarts).containsExactly(BLOCK * 4L)
    }

    // ---- 내려받기 ----

    @Test
    fun `급한 일이 있는 동안에는 멈추지 않고 천천히 받다가, 끝나면 곧바로 제 속도로 받는다`() = runBlocking<Unit> {
        // 한 블록을 받을 때마다 60초를 쉬는 빠르기.
        TestApp(folder.newFolder("slow"), spec(bytes), origin = server.origin, urgentBytesPerSecond = BLOCK / 60L).use { app ->
            app.isUrgent.value = true
            app.download()
            app.await { it.activity is InstallActivity.Receiving }
            assertThat(withTimeoutOrNull(500) { app.await { it.isCheckHeld } }).isNull()
            assertThat(server.rangeStarts).containsExactly(0L)
            app.isUrgent.value = false
            app.awaitInstalled()
            assertThat(server.rangeStarts).containsExactly(0L)
        }
    }

    // ---- 고른 파일에서 옮기기 ----

    @Test
    fun `고른 파일에서 옮기다가 비켜 주고, 옮긴 데서 이어 간다`() = runBlocking<Unit> {
        val picked = folder.newFile("a.gguf").apply { writeBytes(bytes) }
        app.interruptWhen { it is InstallActivity.Receiving && it.doneBytes > BLOCK * 3 }
        app.manager.installFiles(listOf(picked.path))
        val held = app.await { (it.activity as? InstallActivity.Waiting)?.why == Why.YIELDING }
        assertThat(held.activity!!.doneBytes).isAtLeast(BLOCK * 3L)
        // 옮긴 앞부분은 다시 읽지 않는다. 읽는다면 틀린 블록으로 멈춘다.
        damage(picked, 3)
        app.isUrgent.value = false
        assertThat(app.awaitInstalled().file.readBytes()).isEqualTo(bytes)
    }

    @Test
    fun `비켜 주는 동안 시스템이 작업을 거둬도 급한 일이 끝나면 바로 이어 간다`() = runBlocking<Unit> {
        val picked = folder.newFile("a.gguf").apply { writeBytes(bytes) }
        app.isUrgent.value = true
        app.manager.installFiles(listOf(picked.path))
        app.await { (it.activity as? InstallActivity.Waiting)?.why == Why.YIELDING }
        app.jobs.stop(id)
        app.await { (it.activity as? InstallActivity.Waiting)?.why == Why.START }
        app.isUrgent.value = false
        assertThat(app.awaitInstalled().file.readBytes()).isEqualTo(bytes)
    }

    @Test
    fun `비켜 주는 동안 멈춘 파일 설치는 급한 일이 끝나도 다시 시작하지 않는다`() = runBlocking<Unit> {
        val picked = folder.newFile("a.gguf").apply { writeBytes(bytes) }
        app.isUrgent.value = true
        app.manager.installFiles(listOf(picked.path))
        app.await { (it.activity as? InstallActivity.Waiting)?.why == Why.YIELDING }
        app.manager.pause(id)
        app.await { !it.isInProgress && it.request == null }
        app.isUrgent.value = false
        assertThat(withTimeoutOrNull(300) { app.await { it.isInProgress || it.installed != null } }).isNull()
    }

    // ---- 설치한 것을 다시 확인하기 ----

    @Test
    fun `다시 확인하는 일을 미루는 동안은 상한 것으로 여기지 않고, 끝까지 읽은 뒤에 거둔다`() = runBlocking<Unit> {
        val model = installThenDamage()
        app.isUrgent.value = true
        app.manager.verify(id)
        app.await { it.isCheckHeld }
        assertThat(app.manager.find(id)).isEqualTo(model)
        assertThat(app.manager.available(ModelTask.TRANSCRIPTION).first()).containsExactly(model)
        app.isUrgent.value = false
        assertThat(app.awaitProblem()).isEqualTo(InstallProblem(Kind.DAMAGED, 1))
        assertThat(app.manager.find(id)).isNull()
    }

    @Test
    fun `다시 확인하는 일을 미루는 동안 고른 파일은 버리지 않고, 그것으로 갈아 설치한다`() = runBlocking<Unit> {
        installThenDamage()
        app.isUrgent.value = true
        app.manager.verify(id)
        app.await { it.isCheckHeld }
        app.manager.installFiles(listOf(folder.newFile("a.gguf").apply { writeBytes(bytes) }.path))
        app.await { (it.activity as? InstallActivity.Waiting)?.why == Why.YIELDING }
        app.isUrgent.value = false
        assertThat(app.awaitResult()).isEqualTo(InstallResult.Installed)
        assertThat(app.awaitInstalled().file.readBytes()).isEqualTo(bytes)
        assertThat(app.find("doubt")).isNull()
    }

    @Test
    fun `다시 확인하는 일을 미루는 동안 앱이 죽으면, 다시 떴을 때 마저 확인한다`() = runBlocking<Unit> {
        installThenDamage()
        app.isUrgent.value = true
        app.manager.verify(id)
        app.await { it.isCheckHeld }
        app.restart()
        app.await { it.isCheckHeld }
        app.isUrgent.value = false
        assertThat(app.awaitProblem()).isEqualTo(InstallProblem(Kind.DAMAGED, 1))
        // 한 번 끝까지 읽었으면 다시 떠도 또 읽지 않는다.
        app.download()
        app.awaitInstalled()
        app.isUrgent.value = true
        app.manager.verify(id)
        app.await { it.isCheckHeld }
        app.isUrgent.value = false
        app.await { it.activity == null }
        assertThat(app.find("doubt")).isNull()
    }

    @Test
    fun `전에 설치한 판은 읽어 볼 수 없으므로 확인을 기다린다고 하지 않는다`() = runBlocking<Unit> {
        app.download()
        val old = app.awaitInstalled()
        app.awaitResult()
        app.catalog = ModelCatalog(listOf(spec(modelBytes(seed = 2), revision = "r2")))
        app.restart()
        app.await { it.hasUpdate }
        app.isUrgent.value = true
        app.manager.verify(id)
        assertThat(withTimeoutOrNull(300) { app.await { it.activity != null } }).isNull()
        assertThat(app.manager.find(id)).isEqualTo(old)
    }

    @Test
    fun `다시 확인하는 일을 미루는 동안 지울 수 있고, 지운 것은 돌아오지 않는다`() = runBlocking<Unit> {
        app.download()
        app.awaitInstalled()
        app.isUrgent.value = true
        app.manager.verify(id)
        app.await { it.isCheckHeld }
        app.manager.remove(id)
        app.await { it.installed == null && it.activity == null }
        app.isUrgent.value = false
        app.download()
        app.awaitInstalled()
        assertThat(server.rangeStarts).containsExactly(0L, 0L)
    }

    @Test
    fun `다시 읽는 도중에 급한 일이 생기면 그만 읽고, 끝나면 처음부터 다시 읽는다`() = runBlocking<Unit> {
        app.download()
        val model = app.awaitInstalled()
        app.awaitResult()
        val reportsAfter = app.interruptWhen { it is InstallActivity.Verifying && it.doneBytes > BLOCK }
        app.manager.verify(id)
        app.await { it.isCheckHeld }
        assertThat(reportsAfter.get()).isAtMost(5)
        assertThat(app.manager.find(id)).isEqualTo(model)
        // 멈추기 전에 이미 읽은 자리다.
        damage(model.file, 0)
        app.isUrgent.value = false
        assertThat(app.awaitProblem()).isEqualTo(InstallProblem(Kind.DAMAGED, 1))
    }
}
