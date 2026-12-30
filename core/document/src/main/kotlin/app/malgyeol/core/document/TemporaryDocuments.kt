package app.malgyeol.core.document

import android.content.Context
import app.malgyeol.core.common.IoDispatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * 공유 창에 건네거나 저장할 자리를 고르는 동안 들고 있으려고 잠깐 만드는 글 파일.
 *
 * 저장한 것은 바로 지운다. 공유한 것은 받은 앱이 언제 다 읽었는지 알 수 없다. 메일처럼 나중에 읽는 앱을 위해 한 시간은 두고 그 뒤에 지운다.
 */
class TemporaryDocuments @Inject constructor(
    @param:ApplicationContext private val context: Context,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    /** 내보내기 화면의 FileProvider 가 이 폴더를 연다(`export_paths.xml`). */
    private val directory get() = File(context.cacheDir, "exports")

    @Throws(IOException::class)
    internal suspend fun create(fill: suspend (File) -> Unit): File = withContext(io) {
        clearOld()
        directory.mkdirs()
        val file = File(directory, UUID.randomUUID().toString())
        var isDone = false
        try {
            fill(file)
            isDone = true
        } finally {
            if (!isDone) file.delete()
        }
        file
    }

    /** 다 썼다. 여기서 만든 파일이 아니면(녹음의 소리) 그대로 둔다. */
    internal suspend fun release(file: File) = withContext(io) {
        if (file.parentFile == directory) file.delete()
    }

    /** 앱을 켤 때와 새로 만들 때 부른다. */
    suspend fun clearOld() = withContext(io) {
        val oldest = System.currentTimeMillis() - TimeUnit.HOURS.toMillis(1)
        directory.listFiles().orEmpty().filter { it.lastModified() < oldest }.forEach(File::delete)
    }
}
