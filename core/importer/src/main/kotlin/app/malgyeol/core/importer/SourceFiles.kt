package app.malgyeol.core.importer

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.webkit.MimeTypeMap
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject

/** 다른 앱이 건넨 파일에 대해 그 앱이 알려 준 것. 모두 틀릴 수 있다. */
internal data class SourceInfo(val name: String, val extension: String?, val modifiedAt: Long?)

/** 다른 앱이 건넨 파일. 저장소 권한 없이 건네받은 주소로만 읽는다. */
internal interface SourceFiles {
    fun describe(uri: Uri): SourceInfo

    /** @throws ImportException 열 수 없을 때. */
    fun open(uri: Uri): ParcelFileDescriptor
}

internal class ContentSourceFiles @Inject constructor(@ApplicationContext context: Context) : SourceFiles {
    private val resolver = context.contentResolver

    override fun describe(uri: Uri): SourceInfo {
        var name: String? = null
        var modifiedAt: Long? = null
        try {
            // 칸을 골라 물으면 그 칸이 없는 앱은 예외를 던진다. 있는 대로 받아 필요한 것만 본다.
            resolver.query(uri, null, null, null, null)?.use { row ->
                if (!row.moveToFirst()) return@use
                fun <T> read(column: String, get: (Int) -> T): T? =
                    row.getColumnIndex(column).takeIf { it >= 0 && !row.isNull(it) }?.let(get)
                name = read(OpenableColumns.DISPLAY_NAME, row::getString)
                modifiedAt = read(DocumentsContract.Document.COLUMN_LAST_MODIFIED, row::getLong)
                    ?: read(MediaStore.MediaColumns.DATE_MODIFIED, row::getLong)?.times(1000)
            }
        } catch (_: RuntimeException) {
            // 이름을 모를 뿐이다. 열 수 있는지는 open 이 가린다.
        }
        val shown = name ?: uri.lastPathSegment?.substringAfterLast('/').orEmpty()
        return SourceInfo(shown, extensionOf(shown) ?: typeExtension(uri), modifiedAt)
    }

    private fun typeExtension(uri: Uri): String? = try {
        MimeTypeMap.getSingleton().getExtensionFromMimeType(resolver.getType(uri))
    } catch (_: RuntimeException) {
        null
    }

    override fun open(uri: Uri): ParcelFileDescriptor = try {
        resolver.openFileDescriptor(uri, "r") ?: throw ImportException(ImportProblem.UNREADABLE)
    } catch (e: ImportException) {
        throw e
    } catch (e: IOException) {
        throw ImportException(ImportProblem.UNREADABLE, e)
    } catch (e: RuntimeException) {
        // 권한이 사라졌거나(SecurityException) 건넨 앱이 잘못 답했다.
        throw ImportException(ImportProblem.UNREADABLE, e)
    }
}

private val EXTENSION = Regex("(?=.*[a-z])[a-z0-9]{2,5}")

/** 「회의.M4A」의 `m4a`. 「2026.12.29」의 `29` 처럼 확장자로 보이지 않으면 null. */
internal fun extensionOf(name: String): String? =
    name.substringAfterLast('.', "").lowercase().takeIf { EXTENSION.matches(it) }

/** 클라우드에서 바로 흘려 주는 파일은 파이프라서 자리를 옮겨 가며 읽을 수 없다. */
internal fun ParcelFileDescriptor.canSeek(): Boolean = try {
    Os.lseek(fileDescriptor, 0, OsConstants.SEEK_CUR)
    true
} catch (_: ErrnoException) {
    false
}
