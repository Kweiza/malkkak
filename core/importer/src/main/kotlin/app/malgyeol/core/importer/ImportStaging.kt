package app.malgyeol.core.importer

import android.content.Context
import app.malgyeol.core.common.ProcessSession
import app.malgyeol.core.common.RecordingFiles
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 가져오는 동안 파일을 두는 자리. `imports/<실행 표식>/<id>/` 이고, 다 되면 폴더째 녹음 자리로 옮긴다.
 *
 * 녹음 자리에 바로 쓰지 않는 까닭은 [RecordingFiles] 의 폴더에 소리 파일이 있으면
 * 복구가 「끝맺지 못한 녹음」으로 되살리기 때문이다. 가져오다 만 파일은 원본이 따로 있으니 지우는 것이 맞다.
 */
@Singleton
internal class ImportStaging(private val root: File, private val session: ProcessSession) {
    @Inject constructor(@ApplicationContext context: Context, session: ProcessSession) :
        this(File(context.filesDir, "imports"), session)

    /** 녹음 자리와 짜임이 같다. 그래서 폴더째 옮기기만 하면 된다. */
    val files = RecordingFiles(File(root, session.id))

    /** 이름을 함께 적어 둔다. 앱이 죽으면 무엇을 못 가져왔는지 알려 줄 때 쓴다. */
    @Throws(IOException::class)
    fun create(id: String, name: String) {
        val directory = files.directory(id)
        if (!directory.mkdirs()) throw IOException("자리를 만들지 못했다")
        File(directory, NAME_FILE).writeText(name)
    }

    fun remove(id: String) {
        files.directory(id).deleteRecursively()
    }

    /** 다 된 것을 [target] 으로 옮긴다. 같은 볼륨이라 한 번에 된다. */
    @Throws(IOException::class)
    fun moveTo(id: String, target: File) {
        val directory = files.directory(id)
        File(directory, NAME_FILE).delete()
        target.parentFile?.mkdirs()
        if (!directory.renameTo(target)) throw IOException("녹음 자리로 옮기지 못했다")
    }

    /** 앞선 실행이 남긴 것을 지우고, 끝내지 못한 파일의 이름을 돌려준다. */
    fun clearLeftovers(): List<String> {
        val dead = root.listFiles { file -> file.name != session.id }.orEmpty()
        val names = dead.flatMap { it.listFiles().orEmpty().toList() }
            .map { File(it, NAME_FILE) }.filter(File::isFile).map(File::readText).sorted()
        dead.forEach(File::deleteRecursively)
        return names
    }

    private companion object {
        const val NAME_FILE = "name"
    }
}
