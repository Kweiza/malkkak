package app.malgyeol.core.document

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document as Columns
import android.util.Log
import app.malgyeol.core.common.IoDispatcher
import app.malgyeol.core.common.withoutMessage
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import java.io.OutputStream
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** 내보낼 것을 파일로 굳히고, 사용자가 고른 자리에 쓴다. */
class DocumentWriter @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val temporary: TemporaryDocuments,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    /** 지금의 내용으로 굳힌다. 이미 파일로 있는 것은 그대로 가리킨다. */
    @Throws(IOException::class)
    internal suspend fun store(document: Document): Document.Stored = when (document) {
        is Document.Stored -> document
        is Document.Written -> Document.Stored(document.name, document.mimeType, temporary.create { it.writeText(document.render()) })
    }

    /** 굳혀 두었지만 쓰지 않게 됐다. */
    internal suspend fun forget(document: Document.Stored) {
        temporary.release(document.file)
    }

    /** 다 쓰지 못했으면 이번에 새로 만든 문서만 지운다. 원래 있던 문서는 지우지 않는다. */
    @Throws(IOException::class)
    internal suspend fun save(asked: AskedDocument, target: Uri) = withContext(io) {
        val isNew = isNew(target, asked.at) // 쓰기 시작하면 가릴 수 없다.
        var isDone = false
        try {
            // 자리를 여는 순간 원래 있던 내용이 비워진다. 내보낼 것을 읽을 수 있을 때만 연다.
            asked.document.file.inputStream().use { from ->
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
            forget(asked.document)
        }
    }

    /** 파일 앱이 이번에 만든 빈 문서인가. 크기와 고친 때를 다 말해 줄 때만 그렇다고 본다. 모르면 원래 있던 것으로 친다. */
    private fun isNew(target: Uri, askedAt: Long): Boolean = try {
        context.contentResolver.query(target, arrayOf(Columns.COLUMN_SIZE, Columns.COLUMN_LAST_MODIFIED), null, null, null)?.use { row ->
            fun number(column: String) = row.getColumnIndex(column).takeIf { it >= 0 && !row.isNull(it) }?.let(row::getLong)
            val modifiedAt = if (row.moveToFirst() && number(Columns.COLUMN_SIZE) == 0L) number(Columns.COLUMN_LAST_MODIFIED) else null
            modifiedAt != null && modifiedAt >= askedAt / CLOCK_STEP_MS * CLOCK_STEP_MS
        } ?: false
    } catch (e: RuntimeException) {
        Log.w("Document", "고른 문서가 새것인지 모른다: ${e.withoutMessage()}")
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
            Log.w("Document", "만든 문서를 지우지 못했다: ${e.withoutMessage()}")
        } catch (e: RuntimeException) {
            Log.w("Document", "만든 문서를 지우지 못했다: ${e.withoutMessage()}") // 지우는 일을 하지 않는 파일 앱도 있다.
        }
    }

    private companion object {
        const val COPY_BYTES = 256 * 1024

        /** 고친 때를 가장 성기게 적는 저장소(FAT)의 눈금. */
        const val CLOCK_STEP_MS = 2_000L
    }
}
