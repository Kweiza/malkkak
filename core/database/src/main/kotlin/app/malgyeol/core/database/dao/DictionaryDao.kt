package app.malgyeol.core.database.dao

import androidx.room3.Dao
import androidx.room3.Embedded
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Relation
import androidx.room3.Transaction
import app.malgyeol.core.database.entity.DictionaryAliasEntity
import app.malgyeol.core.database.entity.DictionaryTermEntity
import kotlinx.coroutines.flow.Flow

internal data class TermRow(
    @Embedded val term: DictionaryTermEntity,
    @Relation(parentColumns = ["id"], entityColumns = ["term_id"]) val aliases: List<DictionaryAliasEntity>,
)

@Dao
internal interface DictionaryDao {
    @Transaction
    @Query("SELECT * FROM dictionary_terms ORDER BY text COLLATE NOCASE, id")
    fun observe(): Flow<List<TermRow>>

    /** 같은 폴더에 같은 용어가 이미 있으면 거기에 합친다. [id] 가 0 이면 새 용어다. */
    @Transaction
    suspend fun save(id: Long, text: String, heard: List<String>, folderId: Long?) {
        val same = idOf(text, folderId)?.takeIf { it != id }
        val target = when {
            same != null -> same.also { delete(id) }
            id == 0L -> insert(DictionaryTermEntity(text = text, folderId = folderId))
            else -> id.also { update(id, text, folderId); deleteAliases(id) }
        }
        insertAliases(heard.map { DictionaryAliasEntity(target, it) })
    }

    @Query("DELETE FROM dictionary_terms WHERE id = :id")
    suspend fun delete(id: Long)

    // ---- 위의 묶음 안에서만 쓰는 조각 ----

    @Query("SELECT id FROM dictionary_terms WHERE text = :text AND folder_id IS :folderId ORDER BY id LIMIT 1")
    suspend fun idOf(text: String, folderId: Long?): Long?

    @Insert
    suspend fun insert(term: DictionaryTermEntity): Long

    @Query("UPDATE dictionary_terms SET text = :text, folder_id = :folderId WHERE id = :id")
    suspend fun update(id: Long, text: String, folderId: Long?)

    @Query("DELETE FROM dictionary_aliases WHERE term_id = :termId")
    suspend fun deleteAliases(termId: Long)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAliases(aliases: List<DictionaryAliasEntity>)
}
