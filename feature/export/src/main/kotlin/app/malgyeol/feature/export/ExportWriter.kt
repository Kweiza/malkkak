package app.malgyeol.feature.export

import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.util.Log
import androidx.core.content.FileProvider
import app.malgyeol.core.common.IoDispatcher
import app.malgyeol.core.common.withoutMessage
import app.malgyeol.core.importer.ShareReceiverActivity
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.io.OutputStream
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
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
    /** 지금의 내용으로 굳힌다. 소리는 녹음 자리의 것을 그대로 가리킨다. */
    @Throws(IOException::class)
    suspend fun store(payload: ExportPayload): ExportPayload.Stored = when (payload) {
        is ExportPayload.Stored -> payload
        is ExportPayload.Written -> withContext(io) { ExportPayload.Stored(payload.name, payload.mimeType, temporary.create(payload.render())) }
    }

    /** 굳혀 두었지만 쓰지 않게 됐다. */
    suspend fun forget(payload: ExportPayload.Stored) {
        temporary.release(payload.file)
    }

    /** 다 쓰지 못했으면 이번에 새로 만든 문서만 지운다. 원래 있던 문서는 지우지 않는다. */
    @Throws(IOException::class)
    suspend fun save(asked: AskedExport, target: Uri) = withContext(io) {
        val isNew = isNew(target, asked.at) // 쓰기 시작하면 가릴 수 없다.
        var isDone = false
        try {
            // 자리를 여는 순간 원래 있던 내용이 비워진다. 내보낼 것을 읽을 수 있을 때만 연다.
            asked.payload.file.inputStream().use { from ->
                open(target).use { to ->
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
            if (!isDone && isNew) discard(target)
            forget(asked.payload)
        }
    }

    /** 파일 앱이 이번에 만든 빈 문서인가. 크기와 고친 때를 다 말해 줄 때만 그렇다고 본다. 모르면 원래 있던 것으로 친다. */
    private fun isNew(target: Uri, askedAt: Long): Boolean = try {
        context.contentResolver.query(target, arrayOf(Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED), null, null, null)?.use { row ->
            fun number(column: String) = row.getColumnIndex(column).takeIf { it >= 0 && !row.isNull(it) }?.let(row::getLong)
            val modifiedAt = if (row.moveToFirst() && number(Document.COLUMN_SIZE) == 0L) number(Document.COLUMN_LAST_MODIFIED) else null
            modifiedAt != null && modifiedAt >= askedAt / CLOCK_STEP_MS * CLOCK_STEP_MS
        } ?: false
    } catch (e: RuntimeException) {
        Log.w("Export", "고른 문서가 새것인지 모른다: ${e.withoutMessage()}")
        false
    }

    private fun open(target: Uri): OutputStream = try {
        context.contentResolver.openOutputStream(target, "wt")
    } catch (e: RuntimeException) {
        throw IOException(e) // 권한이 사라졌거나 파일 앱이 잘못 답했다.
    } ?: throw IOException("파일을 열어 주지 않는다")

    private fun discard(target: Uri) {
        try {
            DocumentsContract.deleteDocument(context.contentResolver, target)
        } catch (e: IOException) {
            Log.w("Export", "만든 문서를 지우지 못했다: ${e.withoutMessage()}")
        } catch (e: RuntimeException) {
            Log.w("Export", "만든 문서를 지우지 못했다: ${e.withoutMessage()}") // 지우는 일을 하지 않는 파일 앱도 있다.
        }
    }

    /** 공유 창을 여는 Intent. 소리 파일은 복사하지 않고 녹음 자리의 것을 읽기만 하게 건넨다. */
    @Throws(IOException::class)
    suspend fun share(payload: ExportPayload): Intent = withContext(io) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.exports", store(payload).file, payload.name)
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

        /** 고친 때를 가장 성기게 적는 저장소(FAT)의 눈금. */
        const val CLOCK_STEP_MS = 2_000L
    }
}
