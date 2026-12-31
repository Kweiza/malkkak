package app.malgyeol.e2e

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.FileOutputStream
import kotlin.concurrent.thread

/** 클라우드 앱처럼 파일을 파이프로 흘려 준다. 받는 쪽은 자리를 옮겨 가며 읽을 수 없다. */
class StreamingFiles : ContentProvider() {
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val (read, write) = ParcelFileDescriptor.createReliablePipe()
        thread {
            FileOutputStream(write.fileDescriptor).write(bytes)
            if (uri.lastPathSegment == CUT) write.closeWithError("연결이 끊겼다") else write.close()
        }
        return read
    }

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, arguments: Array<String>?, order: String?): Cursor =
        MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply { addRow(arrayOf(uri.lastPathSegment)) }

    override fun getType(uri: Uri) = "audio/mp4"
    override fun onCreate() = true
    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun delete(uri: Uri, selection: String?, arguments: Array<String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, arguments: Array<String>?) = 0

    companion object {
        const val WHOLE = "다 받은 회의.m4a"
        const val CUT = "끊긴 회의.m4a"

        /** 건넬 내용. 시험이 먼저 채운다. */
        @Volatile var bytes = ByteArray(0)

        fun uri(name: String): Uri = Uri.Builder().scheme("content").authority("app.malgyeol.e2e.streams").appendPath(name).build()
    }
}
