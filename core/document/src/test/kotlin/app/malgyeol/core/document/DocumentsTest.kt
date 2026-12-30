package app.malgyeol.core.document

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DocumentsTest {
    @get:Rule val folder = TemporaryFolder()
    private val context: Context = RuntimeEnvironment.getApplication()
    private val scope = CoroutineScope(Dispatchers.IO)

    @After
    fun tearDown() = scope.cancel()

    /** 앱을 새로 켠 것과 같다. */
    private fun documents(io: CoroutineDispatcher = Dispatchers.IO) =
        Documents(DocumentWriter(context, TemporaryDocuments(context, Dispatchers.IO), io), context, scope)

    private suspend fun Documents.settled() = withTimeout(20_000) { state.first { it !is SaveState.Busy } }

    private val target by lazy { File(folder.root, "회의.txt").apply { createNewFile() } }

    private fun text(content: suspend () -> String) = Document.Written("회의.txt", "text/plain", content)

    private fun temporary(): List<File> = context.cacheDir.resolve("exports").listFiles().orEmpty().toList()

    /** 화면이 굳힌 것을 보고 저장할 자리를 고르러 갔다. */
    private fun DocumentHostViewModel.ask() = assertThat(onAsk(state.value as SaveState.Ready)).isTrue()

    /** 앱이 꺼졌다 다시 떠도 시스템이 돌려주는 것. */
    private fun SavedStateHandle.afterDeath() = SavedStateHandle(keys().associateWith { get<Any>(it) })

    /** [content] 를 담아 고르러 갔다 왔다. */
    private fun asked(content: File) = AskedDocument(Document.Stored("회의.txt", "text/plain", content), at = 0)

    @Test
    fun `저장을 누른 때의 내용을 쓰고 나면 잠깐 만든 파일은 남지 않는다`() = runBlocking<Unit> {
        val documents = documents()
        val host = DocumentHostViewModel(SavedStateHandle(), documents)
        var content = "누른 때"
        documents.save(text { content })
        host.ask()
        content = "그 뒤"
        assertThat(temporary()).hasSize(1)

        host.onAnswer(Uri.fromFile(target))
        assertThat(documents.settled()).isEqualTo(SaveState.Saved)
        assertThat(target.readText()).isEqualTo("누른 때")
        assertThat(temporary()).isEmpty()
        assertThat(documents().state.value).isEqualTo(SaveState.Idle)
        host.acknowledge()
        assertThat(documents.state.value).isEqualTo(SaveState.Idle)
    }

    @Test
    fun `자리를 고르는 사이에 앱이 꺼졌다 떠도 고른 자리에 쓴다`() = runBlocking<Unit> {
        val saved = SavedStateHandle()
        documents().let { before ->
            before.save(text { "누른 때" })
            DocumentHostViewModel(saved, before).ask()
        }
        val documents = documents()
        DocumentHostViewModel(saved.afterDeath(), documents).onAnswer(Uri.fromFile(target))
        assertThat(documents.settled()).isEqualTo(SaveState.Saved)
        assertThat(target.readText()).isEqualTo("누른 때")
    }

    @Test
    fun `자리를 고르지 않고 돌아오면 쓰지 않고 잠깐 만든 파일도 치운다`() = runBlocking<Unit> {
        val documents = documents()
        val host = DocumentHostViewModel(SavedStateHandle(), documents)
        documents.save(text { "가나다" })
        host.ask()
        host.onAnswer(null)
        assertThat(documents.state.value).isEqualTo(SaveState.Idle)
        withTimeout(20_000) { while (temporary().isNotEmpty()) delay(10) }
    }

    /** 고르는 창이 둘 뜨면 뒤엣것이 만든 문서에는 쓸 것이 없다. */
    @Test
    fun `저장을 잇달아 눌러도 자리는 한 번만 고른다`() = runBlocking<Unit> {
        val documents = documents()
        val host = DocumentHostViewModel(SavedStateHandle(), documents)
        documents.save(text { "처음" })
        val ready = documents.state.value as SaveState.Ready
        documents.save(text { "다음" })
        assertThat(documents.state.value).isEqualTo(ready)
        host.ask()
        assertThat(host.onAsk(ready)).isFalse()
        documents.save(text { "다음" })
        assertThat(documents.state.value).isEqualTo(SaveState.Asking)
        assertThat(documents.isBusy.first()).isTrue()
        documents.share(text { "공유" }) { error("자리를 고르는 중에는 공유하지 않는다") }
        assertThat(temporary()).hasSize(1)
    }

    @Test
    fun `자리를 고르는 사이에 굳힌 것이 없어졌으면 이번에 만든 빈 문서를 지운다`() = runBlocking<Unit> {
        val files = installFilesApp()
        val documents = documents()
        val host = DocumentHostViewModel(SavedStateHandle(), documents)
        documents.save(text { "가나다" })
        host.ask()
        temporary().forEach(File::delete)
        files.modifiedAt = System.currentTimeMillis()
        host.onAnswer(FilesApp.DOCUMENT)
        assertThat(documents.settled()).isEqualTo(SaveState.Failed)
        assertThat(files.asked).containsExactly("지우기")
        assertThat(documents().state.value).isEqualTo(SaveState.Idle)
    }

    @Test
    fun `만들지 못하면 알리고, 읽고 나면 다시 저장할 수 있다`() = runBlocking<Unit> {
        val documents = documents()
        documents.save(text { throw IOException("공간이 없다") })
        assertThat(documents.state.value).isEqualTo(SaveState.NotPrepared)
        documents.acknowledge()
        documents.save(text { "가나다" })
        assertThat(documents.state.value).isInstanceOf(SaveState.Ready::class.java)
    }

    @Test
    fun `만드는 사이에 화면을 떠나면 자리를 고르러 가지 않는다`() = runBlocking<Unit> {
        val documents = documents()
        val isRendering = CompletableDeferred<Unit>()
        val saving = launch(start = CoroutineStart.UNDISPATCHED) { documents.save(text { isRendering.complete(Unit); awaitCancellation() }) }
        isRendering.await()
        assertThat(documents.isBusy.first()).isTrue()
        saving.cancelAndJoin()
        assertThat(documents.state.value).isEqualTo(SaveState.Idle)
    }

    /** 화면이 만들어졌다가 [body] 뒤에 아주 사라진다. */
    private fun Documents.withHost(body: (DocumentHostViewModel) -> Unit) {
        val store = ViewModelStore()
        val factory = viewModelFactory { initializer { DocumentHostViewModel(SavedStateHandle(), this@withHost) } }
        body(ViewModelProvider.create(store, factory)[DocumentHostViewModel::class])
        store.clear()
    }

    @Test
    fun `고른 자리를 받을 화면이 사라지면 다시 저장할 수 있다`() = runBlocking<Unit> {
        val documents = documents()
        documents.save(text { "가나다" })
        documents.withHost { it.ask() }
        assertThat(documents.isBusy.first()).isFalse()
        // 「활동 유지 안 함」 이면 화면은 사라져도 고른 자리는 다시 뜬 화면으로 돌아온다. 쓸 것은 남아 있어야 한다.
        assertThat(temporary()).hasSize(1)
    }

    /** 남겨 두면 다음에 앱을 열자마자 난데없이 자리를 묻는다. */
    @Test
    fun `고르러 가기 전에 화면이 사라지면 저장하려던 것도 치운다`() = runBlocking<Unit> {
        val documents = documents()
        documents.save(text { "가나다" })
        documents.withHost {}
        assertThat(documents.state.value).isEqualTo(SaveState.Idle)
        withTimeout(20_000) { while (temporary().isNotEmpty()) delay(10) }
    }

    @Test
    fun `공유 창을 다 열 때까지 다른 것을 내보내지 않는다`() = runBlocking<Unit> {
        val documents = documents()
        val shared = mutableListOf<String>()
        documents.share(text { "처음" }) { first ->
            assertThat(documents.isBusy.first()).isTrue()
            documents.share(text { "다음" }) { shared += it.file.readText() }
            shared += first.file.readText()
        }
        assertThat(shared).containsExactly("처음")
        assertThat(documents.state.value).isEqualTo(SaveState.Idle)
    }

    /** 고르지 않았는데 주소가 딸려 오면, 그 문서를 열어 비우게 된다. */
    @Test
    fun `취소했으면 주소가 딸려 와도 고른 것으로 보지 않는다`() {
        val intent = Intent().setData(FilesApp.DOCUMENT)
        assertThat(PickSaveTarget.parseResult(Activity.RESULT_OK, intent)).isEqualTo(FilesApp.DOCUMENT)
        assertThat(PickSaveTarget.parseResult(Activity.RESULT_CANCELED, intent)).isNull()
    }

    @Test
    fun `쓰다 앱이 꺼지면 다음 실행에서 어느 파일인지 알린다`() = runBlocking<Unit> {
        val held = HeldDispatcher()
        val dying = documents(held)
        dying.onAnswer(asked(folder.newFile()), Uri.fromFile(target))
        assertThat(dying.state.value).isEqualTo(SaveState.Writing)

        val next = documents()
        assertThat(next.state.value).isEqualTo(SaveState.Interrupted("회의.txt"))
        next.acknowledge()
        assertThat(documents().state.value).isEqualTo(SaveState.Idle)
        held.release()
        dying.settled()
    }

    /** 풀어 줄 때까지 아무것도 돌리지 않는다. */
    private class HeldDispatcher : CoroutineDispatcher() {
        private val gate = CountDownLatch(1)
        fun release() = gate.countDown()
        override fun dispatch(context: CoroutineContext, block: Runnable) = Dispatchers.IO.dispatch(context) { gate.await(); block.run() }
    }
}
