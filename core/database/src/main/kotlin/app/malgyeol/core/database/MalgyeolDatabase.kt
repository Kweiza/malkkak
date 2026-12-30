package app.malgyeol.core.database

import android.annotation.SuppressLint
import android.content.Context
import androidx.room3.Database
import androidx.room3.Room
import androidx.room3.RoomDatabase
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import app.malgyeol.core.common.Edits
import app.malgyeol.core.common.IoDispatcher
import app.malgyeol.core.common.RecordingFiles
import app.malgyeol.core.common.SpareSpace
import app.malgyeol.core.database.dao.DictionaryDao
import app.malgyeol.core.database.dao.EditDao
import app.malgyeol.core.database.dao.FolderDao
import app.malgyeol.core.database.dao.ProcessingDao
import app.malgyeol.core.database.dao.RecordingDao
import app.malgyeol.core.database.dao.TranscriptDao
import app.malgyeol.core.database.dao.TrashDao
import app.malgyeol.core.database.entity.DictionaryAliasEntity
import app.malgyeol.core.database.entity.DictionaryTermEntity
import app.malgyeol.core.database.entity.EditEntity
import app.malgyeol.core.database.entity.EngineStateEntity
import app.malgyeol.core.database.entity.FolderEntity
import app.malgyeol.core.database.entity.GapEntity
import app.malgyeol.core.database.entity.MarkerEntity
import app.malgyeol.core.database.entity.ProcessingRunEntity
import app.malgyeol.core.database.entity.RecordingEntity
import app.malgyeol.core.database.entity.RunWordsEntity
import app.malgyeol.core.database.entity.SpeakerActivityEntity
import app.malgyeol.core.database.entity.SpeakerEditEntity
import app.malgyeol.core.database.entity.SpeakerEntity
import app.malgyeol.core.database.entity.TranscriptPieceEntity
import app.malgyeol.core.database.entity.TrashClockEntity
import app.malgyeol.core.database.entity.UtteranceEditEntity
import app.malgyeol.core.database.entity.UtteranceEntity
import app.malgyeol.core.database.entity.WordChangeEntity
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
    version = 8,
    entities = [
        FolderEntity::class,
        RecordingEntity::class,
        MarkerEntity::class,
        GapEntity::class,
        ProcessingRunEntity::class,
        EngineStateEntity::class,
        RunWordsEntity::class,
        TrashClockEntity::class,
        TranscriptPieceEntity::class,
        WordEntity::class,
        WordChangeEntity::class,
        SpeakerActivityEntity::class,
        SpeakerEntity::class,
        WordSpeakerEntity::class,
        UtteranceEntity::class,
        EditEntity::class,
        UtteranceEditEntity::class,
        SpeakerEditEntity::class,
        DictionaryTermEntity::class,
        DictionaryAliasEntity::class,
    ],
)
abstract class MalgyeolDatabase : RoomDatabase() {
    internal abstract fun recordings(): RecordingDao
    internal abstract fun folders(): FolderDao
    internal abstract fun processing(): ProcessingDao
    internal abstract fun transcripts(): TranscriptDao
    internal abstract fun edits(): EditDao
    internal abstract fun dictionary(): DictionaryDao
    internal abstract fun trash(): TrashDao

    companion object {
        const val FILE_NAME = "malgyeol.db"
    }
}

/** 앱과 시험이 같은 드라이버와 설정을 쓰게 한다. */
internal fun RoomDatabase.Builder<MalgyeolDatabase>.configured(io: CoroutineDispatcher) =
    // 기기 SQLite 대신 앱에 든 판을 써서 기기와 PC 시험이 같은 엔진으로 돈다.
    setDriver(BundledSQLiteDriver()).setQueryCoroutineContext(io)
        // 녹음과 전사는 다시 만들 수 없다. 표를 비우고 새로 만드는 길(fallbackToDestructiveMigration)은 쓰지 않는다.
        .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8)

@Module
@InstallIn(SingletonComponent::class)
internal object DatabaseModule {
    @Provides
    @Singleton
    fun database(@ApplicationContext context: Context, @IoDispatcher io: CoroutineDispatcher, spare: SpareSpace): MalgyeolDatabase {
        spare.releaseForOpening()
        return Room.databaseBuilder<MalgyeolDatabase>(context, context.getDatabasePath(MalgyeolDatabase.FILE_NAME).path)
            .configured(io)
            .build()
    }

    @Provides
    fun edits(runner: EditRunner): Edits = runner

    @SuppressLint("UsableSpace") // 다른 앱의 캐시를 지워 얻을 공간은 지금 당장 쓸 수 있는 것이 아니다.
    @Provides
    @Singleton
    fun spareSpace(@ApplicationContext context: Context) = SpareSpace(File(context.filesDir, "spare"), context.filesDir::getUsableSpace)

    @Provides
    @Singleton
    fun recordingFiles(@ApplicationContext context: Context) = RecordingFiles(File(context.filesDir, "recordings"))
}
