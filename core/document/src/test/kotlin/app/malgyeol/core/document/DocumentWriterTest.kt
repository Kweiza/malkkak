package app.malgyeol.core.document

import android.net.Uri
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DocumentWriterTest {
    @get:Rule val folder = TemporaryFolder()
    private val context = RuntimeEnvironment.getApplication()
    private val writer = DocumentWriter(context, TemporaryDocuments(context, Dispatchers.Unconfined), Dispatchers.Unconfined)
    private val temporary = File(context.cacheDir, "exports")

    private fun text(content: String = "안녕하세요") = Document.Written("회의.srt", "application/x-subrip") { content }

    @Test
    fun `한 시간이 지난 임시 파일만 치운다`() = runTest {
        writer.store(text("옛것"))
        temporary.listFiles()!!.single().setLastModified(System.currentTimeMillis() - TimeUnit.MINUTES.toMillis(61))
        writer.store(text("방금"))
        writer.store(text("지금"))
        assertThat(temporary.listFiles()!!.map(File::readText)).containsExactly("방금", "지금")
    }

    /** 공간이 모자라 실패한 것이면 쓰다 만 것이 한 시간 동안 그 공간을 더 차지한다. */
    @Test
    fun `임시 파일을 다 만들지 못하면 쓰다 만 것을 남기지 않는다`() = runTest {
        val failure = runCatching {
            TemporaryDocuments(context, Dispatchers.Unconfined).create { it.writeText("반만"); throw IOException("공간이 없다") }
        }.exceptionOrNull()
        assertThat(failure).isInstanceOf(IOException::class.java)
        assertThat(temporary.listFiles()!!).isEmpty()
    }

    private suspend fun asked(document: Document) = AskedDocument(writer.store(document), ASKED_AT)

    @Test
    fun `저장하고 나면 임시 파일만 치우고 녹음의 소리는 둔다`() = runTest {
        val audio = folder.newFile("audio.wav")
        for (document in listOf(text(), Document.Stored("회의.wav", "audio/x-wav", audio))) {
            writer.save(asked(document), Uri.fromFile(folder.newFile()))
            writer.forget(asked(document).document)
        }
        assertThat(temporary.listFiles()!!).isEmpty()
        assertThat(audio.exists()).isTrue()
    }

    @Test
    fun `고른 자리에 그대로 쓰고 못 쓰면 실패라고 말한다`() = runTest {
        val target = folder.newFile("회의.srt").apply { writeText("전에 있던 훨씬 긴 내용이 남으면 안 된다") }
        writer.save(asked(text("가나다")), Uri.fromFile(target))
        assertThat(target.readText()).isEqualTo("가나다")

        val failure = runCatching { writer.save(asked(text()), Uri.fromFile(folder.newFolder("폴더"))) }.exceptionOrNull()
        assertThat(failure).isInstanceOf(IOException::class.java)
    }

    private val files by lazy(::installFilesApp)
    private val lost by lazy { Document.Stored("회의.wav", "audio/x-wav", File(folder.root, "없는 소리.wav")) }

    /** 크기가 [size] 이고 [modifiedAt] 에 고친 문서에 [document] 를 쓰다 실패한 뒤, 파일 앱에 시킨 일. */
    private suspend fun askedAfterFailing(document: Document, size: Long?, modifiedAt: Long?, isOpenable: Boolean = true): List<String> {
        files.asked.clear()
        files.size = size
        files.modifiedAt = modifiedAt
        files.isOpenable = isOpenable
        val result = runCatching { writer.save(asked(document), FilesApp.DOCUMENT) }
        assertThat(result.exceptionOrNull()).isInstanceOf(IOException::class.java)
        return files.asked.toList()
    }

    @Test
    fun `내보내지 못하면 이번에 만든 빈 문서를 지운다`() = runTest {
        assertThat(askedAfterFailing(lost, size = 0, modifiedAt = ASKED_AT + 3_000)).contains("지우기")
        assertThat(askedAfterFailing(text(), size = 0, modifiedAt = ASKED_AT + 3_000, isOpenable = false)).contains("지우기")
        // 고친 때를 초나 2초 단위로만 적는 저장소에서는 고르러 간 때보다 조금 앞서 보인다.
        assertThat(askedAfterFailing(lost, size = 0, modifiedAt = ASKED_AT / 2_000 * 2_000)).contains("지우기")
    }

    @Test
    fun `원래 있던 문서는 내보내지 못해도 지우지 않는다`() = runTest {
        assertThat(askedAfterFailing(lost, size = 30, modifiedAt = ASKED_AT - 60_000)).doesNotContain("지우기")
        assertThat(askedAfterFailing(text(), size = 30, modifiedAt = ASKED_AT - 60_000, isOpenable = false)).doesNotContain("지우기")
        // 전부터 비어 있던 문서도 사용자의 것이고, 고르는 사이에 다른 앱이 채운 문서도 그렇다.
        assertThat(askedAfterFailing(lost, size = 0, modifiedAt = ASKED_AT - 60_000)).doesNotContain("지우기")
        assertThat(askedAfterFailing(lost, size = 30, modifiedAt = ASKED_AT + 3_000)).doesNotContain("지우기")
        // 파일 앱이 말해 주지 않으면 새것이라고 어림하지 않는다.
        assertThat(askedAfterFailing(lost, size = null, modifiedAt = ASKED_AT + 3_000)).doesNotContain("지우기")
        assertThat(askedAfterFailing(lost, size = 0, modifiedAt = null)).doesNotContain("지우기")
    }

    @Test
    fun `내보낼 것을 읽지 못하면 고른 문서를 비우지 않는다`() = runTest {
        assertThat(askedAfterFailing(lost, size = 30, modifiedAt = ASKED_AT - 60_000)).isEmpty()
    }

    private companion object {
        const val ASKED_AT = 1_798_600_001_500L
    }
}
