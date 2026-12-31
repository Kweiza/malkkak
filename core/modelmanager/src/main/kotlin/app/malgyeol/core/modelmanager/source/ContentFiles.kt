package app.malgyeol.core.modelmanager.source

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.core.net.toUri
import java.io.FileInputStream
import java.io.IOException

/** Storage Access Framework 로 읽는다. 저장소 권한도 인터넷 권한도 필요 없다. */
internal class ContentFiles(context: Context) : LocalFiles {
    private val resolver = context.contentResolver

    override fun describe(uri: String): PickedFile = readable {
        val parsed = uri.toUri()
        var name = parsed.lastPathSegment.orEmpty()
        var size: Long? = null
        resolver.query(parsed, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst()) {
                if (!it.isNull(0)) name = it.getString(0)
                if (!it.isNull(1)) size = it.getLong(1)
            }
        }
        PickedFile(name, size ?: descriptor(parsed).use { it.statSize.takeIf { known -> known >= 0 } })
    }

    override fun open(uri: String): FileInputStream = readable {
        ParcelFileDescriptor.AutoCloseInputStream(descriptor(uri.toUri()))
    }

    private fun descriptor(uri: Uri): ParcelFileDescriptor =
        resolver.openFileDescriptor(uri, "r") ?: throw IOException("파일을 내주지 않는다")

    /** 권한이 사라졌거나 파일 앱이 잘못 답한 것도 읽을 수 없는 것으로 친다. */
    private inline fun <T> readable(action: () -> T): T = try {
        action()
    } catch (e: RuntimeException) {
        throw IOException(e)
    }

    override fun hold(uri: String) {
        // 오래 가는 권한을 주지 않는 파일 앱도 있다. 그러면 앱이 떠 있는 동안만 읽는다.
        runCatching { resolver.takePersistableUriPermission(uri.toUri(), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }

    override fun release(uri: String) {
        runCatching { resolver.releasePersistableUriPermission(uri.toUri(), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }
}
