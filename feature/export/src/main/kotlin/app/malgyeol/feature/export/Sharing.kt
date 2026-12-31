package app.malgyeol.feature.export

import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import app.malgyeol.core.document.Document
import app.malgyeol.core.importer.ShareReceiverActivity

/** 공유 창으로 건넬 때만 열리는 자리. 밖에서는 건넨 파일 하나를 읽을 수만 있다. */
class ExportFileProvider : FileProvider()

/** 공유 창을 여는 Intent. 소리 파일은 복사하지 않고 녹음 자리의 것을 읽기만 하게 건넨다. */
internal fun Context.shareIntent(document: Document.Stored): Intent {
    val uri = FileProvider.getUriForFile(this, "$packageName.exports", document.file, document.name)
    val send = Intent(Intent.ACTION_SEND)
        .setType(document.mimeType)
        .putExtra(Intent.EXTRA_STREAM, uri)
        .putExtra(Intent.EXTRA_TITLE, document.name)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = ClipData.newUri(contentResolver, document.name, uri)
    // 이 앱으로 다시 가져오는 것은 뜻이 없다.
    return Intent.createChooser(send, null).putExtra(
        Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(this, ShareReceiverActivity::class.java)),
    )
}
