package app.malgyeol.feature.export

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
 * 공유 창에 건네려고 잠깐 만드는 글 파일.
 *
 * 받은 앱이 언제 다 읽었는지는 알 수 없다. 메일처럼 나중에 읽는 앱을 위해 한 시간은 두고 그 뒤에 지운다.
 */
class TemporaryExports @Inject constructor(
    @param:ApplicationContext private val context: Context,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    private val directory get() = File(context.cacheDir, "exports")

    @Throws(IOException::class)
    internal suspend fun create(text: String): File = withContext(io) {
        clearOld()
        File(directory, UUID.randomUUID().toString()).apply {
            parentFile?.mkdirs()
            writeText(text)
        }
    }

    /** 앱을 켤 때와 새로 공유할 때 부른다. */
    suspend fun clearOld() = withContext(io) {
        val oldest = System.currentTimeMillis() - TimeUnit.HOURS.toMillis(1)
        directory.listFiles().orEmpty().filter { it.lastModified() < oldest }.forEach(File::delete)
    }
}
