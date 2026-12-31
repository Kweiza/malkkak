package app.malgyeol

import android.content.Context
import java.io.File

/** 시험할 때만 쓰는 서버의 주소. `files/<name>` 에 적어 둔다. 없으면 null. 릴리스 앱에는 이 코드가 없다. */
internal fun Context.testOrigin(name: String): String? = File(filesDir, name).takeIf(File::isFile)?.readText()?.trim()
