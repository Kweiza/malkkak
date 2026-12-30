package app.malgyeol.feature.export

import android.os.Bundle
import java.io.File

/**
 * 저장할 자리를 고르러 갈 때 들고 있던 것. 파일 앱을 보는 사이에 시스템이 이 앱을 끄기도 해서, 다시 떠도 돌려받는 꼴로 남긴다.
 *
 * @property at 고르러 간 때(epoch ms). 그 뒤에 생긴 빈 문서면 파일 앱이 이번에 만든 것이다.
 */
internal data class AskedExport(val payload: ExportPayload.Stored, val at: Long) {
    fun toBundle() = Bundle().apply {
        putString(NAME, payload.name)
        putString(TYPE, payload.mimeType)
        putString(FILE, payload.file.path)
        putLong(AT, at)
    }

    companion object {
        private const val NAME = "name"
        private const val TYPE = "type"
        private const val FILE = "file"
        private const val AT = "at"

        fun from(bundle: Bundle) = AskedExport(
            ExportPayload.Stored(bundle.getString(NAME)!!, bundle.getString(TYPE)!!, File(bundle.getString(FILE)!!)), bundle.getLong(AT),
        )
    }
}
