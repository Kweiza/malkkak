package app.malgyeol.core.document

import android.os.Bundle
import java.io.File

/** 앱 밖으로 내보낼 파일 하나. 이름과 종류가 정해져 있다. */
sealed interface Document {
    val name: String
    val mimeType: String

    /** 파일로 있는 것. */
    data class Stored(override val name: String, override val mimeType: String, val file: File) : Document

    /** @property render 몇 시간짜리 전사는 글로 만드는 데도 시간이 걸린다. 쓸 때 만든다. */
    class Written(override val name: String, override val mimeType: String, val render: suspend () -> String) : Document
}

/**
 * 저장할 자리를 고르러 갈 때 들고 있던 것. 파일 앱을 보는 사이에 시스템이 이 앱을 끄기도 해서, 다시 떠도 돌려받는 꼴로 남긴다.
 *
 * @property at 고르러 간 때(epoch ms). 그 뒤에 생긴 빈 문서면 파일 앱이 이번에 만든 것이다.
 */
internal data class AskedDocument(val document: Document.Stored, val at: Long) {
    fun toBundle() = Bundle().apply {
        putString(NAME, document.name)
        putString(TYPE, document.mimeType)
        putString(FILE, document.file.path)
        putLong(AT, at)
    }

    companion object {
        private const val NAME = "name"
        private const val TYPE = "type"
        private const val FILE = "file"
        private const val AT = "at"

        fun from(bundle: Bundle) = AskedDocument(
            Document.Stored(bundle.getString(NAME)!!, bundle.getString(TYPE)!!, File(bundle.getString(FILE)!!)), bundle.getLong(AT),
        )
    }
}
