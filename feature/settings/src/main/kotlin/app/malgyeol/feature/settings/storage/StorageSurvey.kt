package app.malgyeol.feature.settings.storage

import android.content.Context
import app.malgyeol.core.common.IoDispatcher
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.common.usedBytes
import app.malgyeol.core.database.RecordingRepository
import app.malgyeol.core.database.Trash
import app.malgyeol.core.database.model.RecordingQuery
import app.malgyeol.core.database.model.RecordingState
import app.malgyeol.core.database.model.totalBytes
import app.malgyeol.core.modelmanager.ModelManager
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.withContext

/** 개수와 크기. */
internal data class Amount(val count: Int, val bytes: Long)

/**
 * 앱이 쓰는 저장공간.
 *
 * @property recordings 녹음과 파형. [originals] 와 [trash] 는 뺀다.
 * @property originals 밖에서 가져온 파일을 받은 그대로 함께 둔 것.
 * @property trash 휴지통에 든 녹음과 딸린 모든 것.
 * @property texts 전사한 글, 고친 기록, 자주 쓰는 단어가 든 DB.
 * @property temporary 처리하거나 공유하느라 잠깐 만든 것. 앱과 시스템이 저절로 지운다.
 */
internal data class StorageUse(
    val recordings: Amount,
    val originals: Amount,
    val trash: Amount,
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
    private val trash: Trash,
    private val io: CoroutineDispatcher,
    private val modelBytes: suspend () -> Long,
    private val freeBytes: suspend () -> Long,
) {
    @Inject constructor(
        @ApplicationContext context: Context,
        files: RecordingFiles,
        recordings: RecordingRepository,
        trash: Trash,
        models: ModelManager,
        @IoDispatcher io: CoroutineDispatcher,
    ) : this(context, files, recordings, trash, io, models::usedSpace, models::availableSpace)

    private val originalsDeleted = MutableSharedFlow<Unit>()

    /** 휴지통을 비우는 동안에는 파일이 하나씩 없어지므로 그때마다 다시 잰다. */
    fun observe(): Flow<StorageUse> = merge(recordings.observeRemoved(), originalsDeleted).conflate().map { measure() }

    suspend fun measure(): StorageUse = withContext(io) {
        val trashed = trash.observe().first()
        // 지우는 중인 것은 휴지통에도 녹음에도 세지 않는다.
        val ids = files.storedIds() - recordings.observeRemoved().first()
        val all = ids.sumOf(files::size)
        val originals = ids.mapNotNull(files::storedOriginal).map(File::length)
        val speech = ids.flatMap(files::storedSpeech).sumOf(File::length)
        StorageUse(
            recordings = Amount(ids.size, all - originals.sum() - speech),
            originals = Amount(originals.size, originals.sum()),
            trash = Amount(trashed.size, trashed.totalBytes),
            texts = context.databaseList().sumOf { context.getDatabasePath(it).length() },
            models = modelBytes(),
            temporary = speech + context.cacheDir.usedBytes() + context.codeCacheDir.usedBytes(),
            free = freeBytes(),
        )
    }

    /** 가져온 파일의 원본만 지운다. 지금 가져오는 중인 것은 아직 원본에서 소리를 읽고 있어 건드리지 않는다. */
    suspend fun deleteOriginals() = withContext(io) {
        recordings.observe(RecordingQuery()).first().filter { it.state == RecordingState.SAVED }
            .forEach { files.storedOriginal(it.id)?.delete() }
        originalsDeleted.emit(Unit)
    }
}
