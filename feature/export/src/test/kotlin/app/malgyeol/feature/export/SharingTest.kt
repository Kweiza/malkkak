package app.malgyeol.feature.export

import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import app.malgyeol.core.document.Document
import app.malgyeol.core.document.DocumentWriter
import app.malgyeol.core.document.Documents
import app.malgyeol.core.document.TemporaryDocuments
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SharingTest {
    private val context = RuntimeEnvironment.getApplication()

    /** FileProvider 는 폴더 규칙을 정적으로 기억하는데, Robolectric 은 시험마다 앱 폴더를 바꾼다. */
    @Before
    fun forgetFolders() {
        val cache = FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }
        (cache.get(null) as MutableMap<*, *>).clear()
    }

    /** 공유 창이 받은 앱에 건네는 것. */
    private fun sent(document: Document.Stored): Intent =
        checkNotNull(IntentCompat.getParcelableExtra(context.shareIntent(document), Intent.EXTRA_INTENT, Intent::class.java))

    /** 글을 굳히는 폴더를 FileProvider 가 여는지도 함께 본다. */
    @Test
    fun `글을 공유하면 읽기 권한과 이름만 붙은 주소를 건넨다`() = runTest {
        val writer = DocumentWriter(context, TemporaryDocuments(context, Dispatchers.Unconfined), Dispatchers.Unconfined)
        lateinit var document: Document.Stored
        Documents(writer, context, this).share(Document.Written("회의.srt", "application/x-subrip") { "안녕하세요" }) { document = it }
        val intent = sent(document)
        val uri = checkNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
        assertThat(uri.scheme).isEqualTo("content")
        assertThat(intent.type).isEqualTo("application/x-subrip")
        assertThat(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION).isNotEqualTo(0)
        assertThat(intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION).isEqualTo(0)
        assertThat(intent.clipData!!.getItemAt(0).uri).isEqualTo(uri)
        assertThat(uri.getQueryParameter("displayName")).isEqualTo("회의.srt")
        assertThat(document.file.readText()).isEqualTo("안녕하세요")
    }

    @Test
    fun `소리는 복사하지 않고 녹음 자리의 것을 건넨다`() {
        val audio = File(context.filesDir, "recordings/a/audio.wav").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(10)) }
        val uri = checkNotNull(IntentCompat.getParcelableExtra(sent(Document.Stored("회의.wav", "audio/x-wav", audio)), Intent.EXTRA_STREAM, Uri::class.java))
        assertThat(uri.path).isEqualTo("/recordings/a/audio.wav")
    }
}
