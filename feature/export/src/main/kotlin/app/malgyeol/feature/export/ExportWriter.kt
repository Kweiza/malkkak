package app.malgyeol.feature.export

import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.content.FileProvider
import app.malgyeol.core.common.IoDispatcher
import app.malgyeol.core.importer.ShareReceiverActivity
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** 공유 창으로 건넬 때만 열리는 자리. 밖에서는 건넨 파일 하나를 읽을 수만 있다. */
class ExportFileProvider : FileProvider()

/** 이름과 종류가 정해진 내보낼 것. */
internal sealed interface ExportPayload {
    val name: String
    val mimeType: String

    data class Stored(override val name: String, override val mimeType: String, val file: File) : ExportPayload

    /** @property render 몇 시간짜리 전사는 글로 만드는 데도 시간이 걸린다. 쓸 때 만든다. */
    class Written(override val name: String, override val mimeType: String, val render: () -> String) : ExportPayload
}

/** 사용자가 고른 자리에 쓰거나 공유 창에 건넬 준비를 한다. 이 둘 말고는 밖으로 나가는 길이 없다. */
internal class ExportWriter @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val temporary: TemporaryExports,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    /** 다 쓰지 못했으면 반쪽짜리 파일을 지운다. 열지도 못했으면 사용자가 전에 둔 파일일 수 있어 그대로 둔다. */
    @Throws(IOException::class)
    suspend fun save(payload: ExportPayload, target: Uri) = withContext(io) {
        val output = try {
            context.contentResolver.openOutputStream(target, "wt")
        } catch (e: RuntimeException) {
            throw IOException(e) // 권한이 사라졌거나 파일 앱이 잘못 답했다.
        } ?: throw IOException("파일을 열어 주지 않는다")
        var isDone = false
        try {
            output.use { to ->
                payload.open().use { from ->
                    val buffer = ByteArray(COPY_BYTES)
                    while (true) {
                        ensureActive()
                        val count = from.read(buffer)
                        if (count < 0) break
                        to.write(buffer, 0, count)
                    }
                }
            }
            isDone = true
        } finally {
            if (!isDone) withContext(NonCancellable) { discard(target) }
        }
    }

    private fun ExportPayload.open(): InputStream = when (this) {
        is ExportPayload.Stored -> file.inputStream()
        is ExportPayload.Written -> render().byteInputStream()
    }

    private fun discard(target: Uri) {
        runCatching { DocumentsContract.deleteDocument(context.contentResolver, target) }
    }

    /** 공유 창을 여는 Intent. 소리 파일은 복사하지 않고 녹음 자리의 것을 읽기만 하게 건넨다. */
    @Throws(IOException::class)
    suspend fun share(payload: ExportPayload): Intent = withContext(io) {
        val file = when (payload) {
            is ExportPayload.Stored -> payload.file
            is ExportPayload.Written -> temporary.create(payload.render())
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.exports", file, payload.name)
        val send = Intent(Intent.ACTION_SEND)
            .setType(payload.mimeType)
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_TITLE, payload.name)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newUri(context.contentResolver, payload.name, uri)
        // 이 앱으로 다시 가져오는 것은 뜻이 없다.
        Intent.createChooser(send, null).putExtra(
            Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(context, ShareReceiverActivity::class.java)),
        )
    }

    private companion object {
        const val COPY_BYTES = 256 * 1024
    }
}
