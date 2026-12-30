package app.malgyeol.e2e

import android.content.ComponentName
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.test.platform.app.InstrumentationRegistry

/**
 * 말깍에 파일을 건네는 다른 앱의 역할. 시험 앱이 제 이름으로 「다운로드」에 파일을 넣고 그 주소를 공유한다.
 *
 * 소리 파일은 scripts/android/verify_import.py 가 만들어 [SOURCE] 에 넣어 둔다.
 */
class SharedFiles(packageName: String) {
    val receiver = "$packageName/app.malgyeol.core.importer.ShareReceiverActivity"
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.context
    private val resolver = context.contentResolver
    private val added = mutableListOf<Uri>()

    /** [source] 의 내용으로 [name] 이라는 파일을 만든다. */
    fun add(source: String, name: String): Uri = add(read(source), name, "audio/mp4")

    fun add(content: ByteArray, name: String, type: String): Uri {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, type)
        }
        val uri = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
        added += uri
        checkNotNull(resolver.openOutputStream(uri)).use { it.write(content) }
        return uri
    }

    fun read(source: String): ByteArray = ParcelFileDescriptor.AutoCloseInputStream(
        instrumentation.uiAutomation.executeShellCommand("cat $SOURCE/$source"),
    ).use { it.readBytes() }

    fun remove() {
        added.forEach { resolver.delete(it, null, null) }
        added.clear()
    }

    /** 공유 메뉴에서 말깍을 고른 것과 같다. */
    fun share(uris: List<Uri>) {
        val intent = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.single())
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        }
        intent.setType("audio/*").setComponent(ComponentName.unflattenFromString(receiver))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(intent)
    }

    companion object {
        const val SOURCE = "/data/local/tmp/malgyeol-import"
        const val SHORT = "short.m4a"

        /** 10분짜리. 가져오는 도중에 손댈 틈이 있다. 풀면 58MB 다. */
        const val LONG = "long.m4a"
    }
}
