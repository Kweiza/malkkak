package app.malgyeol.feature.settings.storage

import android.content.Context
import app.malgyeol.core.common.IoDispatcher
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.database.RecordingRepository
import app.malgyeol.core.database.model.RecordingQuery
import app.malgyeol.core.database.model.RecordingState
import app.malgyeol.core.modelmanager.ModelManager
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** 개수와 크기. */
internal data class Amount(val count: Int, val bytes: Long)

/**
 * 앱이 쓰는 저장공간.
 *
 * @property recordings 녹음과 파형. [originals] 는 뺀다.
 * @property originals 밖에서 가져온 파일을 받은 그대로 함께 둔 것.
 * @property texts 전사한 글, 고친 기록, 사전이 든 DB.
 * @property temporary 처리하거나 공유하느라 잠깐 만든 것. 앱과 시스템이 저절로 지운다.
 */
internal data class StorageUse(
    val recordings: Amount,
    val originals: Amount,
    val texts: Long,
    val models: Long,
    val temporary: Long,
    val free: Long,
)

/** 파일의 크기를 직접 잰다. DB 에 적힌 크기는 뒤에 지운 것을 모른다. */
internal class StorageSurvey(
    private val context: Context,
    private val files: RecordingFiles,
    private val recordings: RecordingRepository,
    private val io: CoroutineDispatcher,
    private val modelBytes: suspend () -> Long,
    private val freeBytes: suspend () -> Long,
) {
    @Inject constructor(
        @ApplicationContext context: Context,
        files: RecordingFiles,
        recordings: RecordingRepository,
        models: ModelManager,
        @IoDispatcher io: CoroutineDispatcher,
    ) : this(context, files, recordings, io, models::usedSpace, models::availableSpace)

    suspend fun measure(): StorageUse = withContext(io) {
        val ids = files.storedIds()
        val all = ids.sumOf { files.directory(it).size() }
        val originals = ids.mapNotNull(files::storedOriginal).map(File::length)
        val speech = ids.sumOf { files.speech(it).length() }
        StorageUse(
            recordings = Amount(ids.size, all - originals.sum() - speech),
            originals = Amount(originals.size, originals.sum()),
            texts = context.databaseList().sumOf { context.getDatabasePath(it).length() },
            models = modelBytes(),
            temporary = speech + context.cacheDir.size() + context.codeCacheDir.size(),
            free = freeBytes(),
        )
    }

    /** 가져온 파일의 원본만 지운다. 지금 가져오는 중인 것은 아직 원본에서 소리를 읽고 있어 건드리지 않는다. */
    suspend fun deleteOriginals() = withContext(io) {
        recordings.observe(RecordingQuery()).first().filter { it.state == RecordingState.SAVED }
            .forEach { files.storedOriginal(it.id)?.delete() }
    }

    private fun File.size(): Long = walk().filter(File::isFile).sumOf(File::length)
}
