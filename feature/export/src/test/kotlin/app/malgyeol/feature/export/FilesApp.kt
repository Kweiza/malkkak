package app.malgyeol.feature.export

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract.Document
import java.io.File
import java.io.FileNotFoundException
import org.robolectric.Robolectric

/** 고른 자리를 내주는 파일 앱. 문서는 하나뿐이다. 무엇을 열었고 지웠는지 적어 둔다. */
internal class FilesApp : ContentProvider() {
    var isOpenable = true
    var size: Long? = 0
    var modifiedAt: Long? = null
    val asked = mutableListOf<String>()

    override fun onCreate() = true
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        asked += "열기"
        if (!isOpenable) throw FileNotFoundException()
        size = 0
        return ParcelFileDescriptor.open(File("/dev/null"), ParcelFileDescriptor.MODE_WRITE_ONLY)
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        if (method == "android:deleteDocument") asked += "지우기"
        return Bundle()
    }

    override fun getType(uri: Uri): String? = null

    /** 모르는 칸은 빼고 답한다. 파일 앱마다 답하는 칸이 다르다. */
    override fun query(uri: Uri, columns: Array<String>?, where: String?, values: Array<String>?, sort: String?): Cursor {
        val known = mapOf(Document.COLUMN_SIZE to size, Document.COLUMN_LAST_MODIFIED to modifiedAt).filterValues { it != null }
        return MatrixCursor(known.keys.toTypedArray()).apply { addRow(known.values) }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, where: String?, values: Array<String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, where: String?, arguments: Array<String>?) = 0

    companion object {
        val DOCUMENT: Uri = Uri.parse("content://files/document/1")
    }
}

internal fun installFilesApp(): FilesApp = Robolectric.buildContentProvider(FilesApp::class.java).create("files").get()
