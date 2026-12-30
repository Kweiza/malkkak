package app.malgyeol.feature.export

import android.media.MediaFormat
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
import java.time.OffsetDateTime
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowMediaExtractor
import org.robolectric.shadows.util.DataSource

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExportContentTest {
    @get:Rule val folder = TemporaryFolder()
    private val context = RuntimeEnvironment.getApplication()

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
