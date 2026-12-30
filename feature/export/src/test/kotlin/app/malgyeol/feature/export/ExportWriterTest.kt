package app.malgyeol.feature.export

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.media.MediaFormat
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.export.ExportDocument
import app.malgyeol.core.export.ExportFormat
import app.malgyeol.core.export.ExportOptions
import app.malgyeol.core.export.ExportSpan
import app.malgyeol.core.export.ExportSpeaker
import app.malgyeol.core.export.ExportUtterance
import app.malgyeol.core.export.TextVersion
import app.malgyeol.core.export.render
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.time.OffsetDateTime
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowMediaExtractor
import org.robolectric.shadows.util.DataSource

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExportWriterTest {
    @get:Rule val folder = TemporaryFolder()
    private val context = RuntimeEnvironment.getApplication()
    private val writer = ExportWriter(context, TemporaryExports(context, Dispatchers.Unconfined), Dispatchers.Unconfined)
    private val temporary = File(context.cacheDir, "exports")

    /** FileProvider 는 폴더 규칙을 정적으로 기억하는데, Robolectric 은 시험마다 앱 폴더를 바꾼다. */
    @Before
    fun forgetFolders() {
        val cache = FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }
        (cache.get(null) as MutableMap<*, *>).clear()
    }

    private fun text(content: String = "안녕하세요") = ExportPayload.Written("회의.srt", "application/x-subrip") { content }

    private fun sent(chooser: Intent): Intent =
        checkNotNull(IntentCompat.getParcelableExtra(chooser, Intent.EXTRA_INTENT, Intent::class.java))

    @Test
    fun `글을 공유하면 읽기 권한과 이름만 붙은 주소를 건넨다`() = runTest {
        val intent = sent(writer.share(text()))
        val uri = checkNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
        assertThat(uri.scheme).isEqualTo("content")
        assertThat(intent.type).isEqualTo("application/x-subrip")
        assertThat(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION).isNotEqualTo(0)
        assertThat(intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION).isEqualTo(0)
        assertThat(intent.clipData!!.getItemAt(0).uri).isEqualTo(uri)
        assertThat(uri.getQueryParameter("displayName")).isEqualTo("회의.srt")
        assertThat(temporary.listFiles()!!.single().readText()).isEqualTo("안녕하세요")
    }

    @Test
    fun `소리는 복사하지 않고 녹음 자리의 것을 건넨다`() = runTest {
        val audio = File(context.filesDir, "recordings/a/audio.wav").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(10)) }
        writer.share(ExportPayload.Stored("회의.wav", "audio/x-wav", audio))
        assertThat(temporary.listFiles().orEmpty()).isEmpty()
    }

    @Test
    fun `한 시간이 지난 임시 파일만 치운다`() = runTest {
        writer.share(text("옛것"))
        temporary.listFiles()!!.single().setLastModified(System.currentTimeMillis() - TimeUnit.MINUTES.toMillis(61))
        writer.share(text("방금"))
        writer.share(text("지금"))
        assertThat(temporary.listFiles()!!.map(File::readText)).containsExactly("방금", "지금")
    }

    @Test
    fun `고른 자리에 그대로 쓰고 못 쓰면 실패라고 말한다`() = runTest {
        val target = folder.newFile("회의.srt").apply { writeText("전에 있던 훨씬 긴 내용이 남으면 안 된다") }
        writer.save(text("가나다"), Uri.fromFile(target))
        assertThat(target.readText()).isEqualTo("가나다")

        val failure = runCatching { writer.save(text(), Uri.fromFile(folder.newFolder("폴더"))) }.exceptionOrNull()
        assertThat(failure).isInstanceOf(IOException::class.java)
    }

    /** 고른 자리를 내주는 파일 앱. 지우라는 말을 들었는지 적어 둔다. */
    class Files : ContentProvider() {
        var isOpenable = true
        val deleted = mutableListOf<String>()

        override fun onCreate() = true
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
            if (isOpenable) ParcelFileDescriptor.open(File("/dev/null"), ParcelFileDescriptor.MODE_WRITE_ONLY)
            else throw FileNotFoundException()

        override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
            if (method == "android:deleteDocument") deleted += method
            return Bundle()
        }

        override fun getType(uri: Uri): String? = null
        override fun query(uri: Uri, columns: Array<String>?, where: String?, values: Array<String>?, sort: String?): Cursor? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, where: String?, values: Array<String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, where: String?, arguments: Array<String>?) = 0
    }

    @Test
    fun `쓰다 만 파일은 지우지만 열지도 못한 파일은 건드리지 않는다`() = runTest {
        val files = Robolectric.buildContentProvider(Files::class.java).create("files").get()
        val target = Uri.parse("content://files/document/1")
        val broken = ExportPayload.Written("회의.txt", "text/plain") { throw IOException("전사를 읽지 못했다") }

        assertThat(runCatching { writer.save(broken, target) }.exceptionOrNull()).isInstanceOf(IOException::class.java)
        assertThat(files.deleted).hasSize(1)

        files.isOpenable = false
        assertThat(runCatching { writer.save(text(), target) }.exceptionOrNull()).isInstanceOf(IOException::class.java)
        assertThat(files.deleted).hasSize(1)
    }

    @Test
    fun `가져온 원본이 있으면 그것을, 없으면 녹음한 WAV 를 내보낸다`() {
        val files = RecordingFiles(folder.newFolder("recordings"))
        assertThat(files.audioToExport("a")).isNull()
        files.directory("a").mkdirs()
        files.audio("a").writeBytes(ByteArray(100))
        assertThat(files.audioToExport("a")).isEqualTo(AudioToExport(files.audio("a"), 100, isImported = false))
        val original = File(files.directory("a"), "original.m4a").apply { writeBytes(ByteArray(30)) }
        assertThat(files.audioToExport("a")).isEqualTo(AudioToExport(original, 30, isImported = true))
    }

    @Test
    fun `전에 가져온 영상이 남아 있어도 소리만 내보낸다`() {
        val files = RecordingFiles(folder.newFolder("recordings"))
        files.directory("a").mkdirs()
        files.audio("a").writeBytes(ByteArray(100))
        val original = File(files.directory("a"), "original.mp4").apply { writeBytes(ByteArray(30)) }
        val soundOnly = AudioToExport(files.audio("a"), 100, isImported = false)

        /** 추출기가 원본에서 이 트랙들을 보게 한다. */
        fun holds(vararg tracks: String) {
            val name = tracks.joinToString()
            for (mime in tracks) {
                val format = MediaFormat().apply { setString(MediaFormat.KEY_MIME, mime) }
                ShadowMediaExtractor.addTrack(DataSource.toDataSource(name), format, ByteArray(0))
            }
            DataSource.setFileDescriptorTransform { _, _ -> name }
        }
        holds("video/avc", "audio/mp4a-latm")
        assertThat(files.audioToExport("a")).isEqualTo(soundOnly)
        holds("application/octet-stream", "audio/mp4a-latm")
        assertThat(files.audioToExport("a")).isEqualTo(soundOnly)
        holds("audio/mp4a-latm")
        assertThat(files.audioToExport("a")).isEqualTo(AudioToExport(original, 30, isImported = true))

        // 무엇이 들었는지 모르면 보내지 않는다.
        DataSource.setFileDescriptorTransform { _, _ -> error("읽지 못했다") }
        assertThat(files.audioToExport("a")).isEqualTo(soundOnly)
    }

    @Test
    fun `앱의 말로 채운 글이 나온다`() {
        val document = ExportDocument(
            "회의", OffsetDateTime.parse("2026-12-29T15:04:05+09:00"), 3_720_000, TextVersion.EDITED,
            listOf(ExportUtterance(0, 1_000, ExportSpeaker.Person(2, null, isUncertain = true), listOf(ExportSpan("네", time = null)))),
        )
        val text = document.render(ExportFormat.TXT, ExportOptions(), context.resources.exportLabels())
        assertThat(text).isEqualTo("회의\n2026년 12월 29일 화요일 오후 3:04 · 1시간 2분\n\n[00:00:00] 화자 2 (추정): 네\n")
    }
}
