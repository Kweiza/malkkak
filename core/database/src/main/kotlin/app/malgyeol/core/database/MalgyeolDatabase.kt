package app.malgyeol.core.database

import android.content.Context
import androidx.room3.Database
import androidx.room3.Room
import androidx.room3.RoomDatabase
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import app.malgyeol.core.common.IoDispatcher
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.database.dao.FolderDao
import app.malgyeol.core.database.dao.ProcessingDao
import app.malgyeol.core.database.dao.RecordingDao
import app.malgyeol.core.database.dao.TranscriptDao
import app.malgyeol.core.database.entity.EngineStateEntity
import app.malgyeol.core.database.entity.FolderEntity
import app.malgyeol.core.database.entity.GapEntity
import app.malgyeol.core.database.entity.MarkerEntity
import app.malgyeol.core.database.entity.ProcessingRunEntity
import app.malgyeol.core.database.entity.RecordingEntity
import app.malgyeol.core.database.entity.SpeakerActivityEntity
import app.malgyeol.core.database.entity.SpeakerEntity
import app.malgyeol.core.database.entity.TranscriptPieceEntity
import app.malgyeol.core.database.entity.UtteranceEditEntity
import app.malgyeol.core.database.entity.UtteranceEntity
import app.malgyeol.core.database.entity.WordEntity
import app.malgyeol.core.database.entity.WordSpeakerEntity
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher

@Database(
    version = 1,
    entities = [
        FolderEntity::class,
        RecordingEntity::class,
        MarkerEntity::class,
        GapEntity::class,
        ProcessingRunEntity::class,
        EngineStateEntity::class,
        TranscriptPieceEntity::class,
        WordEntity::class,
        SpeakerActivityEntity::class,
        SpeakerEntity::class,
        WordSpeakerEntity::class,
        UtteranceEntity::class,
        UtteranceEditEntity::class,
    ],
)
abstract class MalgyeolDatabase : RoomDatabase() {
    internal abstract fun recordings(): RecordingDao
    internal abstract fun folders(): FolderDao
    internal abstract fun processing(): ProcessingDao
    internal abstract fun transcripts(): TranscriptDao

    companion object {
        const val FILE_NAME = "malgyeol.db"
    }
}

/** 앱과 시험이 같은 드라이버와 설정을 쓰게 한다. */
internal fun RoomDatabase.Builder<MalgyeolDatabase>.configured(io: CoroutineDispatcher) =
    // 기기 SQLite 대신 앱에 든 판을 써서 기기와 PC 시험이 같은 엔진으로 돈다.
    setDriver(BundledSQLiteDriver()).setQueryCoroutineContext(io)

@Module
@InstallIn(SingletonComponent::class)
internal object DatabaseModule {
    @Provides
    @Singleton
    fun database(@ApplicationContext context: Context, @IoDispatcher io: CoroutineDispatcher): MalgyeolDatabase =
        Room.databaseBuilder<MalgyeolDatabase>(context, context.getDatabasePath(MalgyeolDatabase.FILE_NAME).path)
            .configured(io)
            .build()

    @Provides
    @Singleton
    fun recordingFiles(@ApplicationContext context: Context) = RecordingFiles(File(context.filesDir, "recordings"))
}
