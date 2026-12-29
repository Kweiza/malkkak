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
import app.malgyeol.core.database.model.Term
import app.malgyeol.core.database.model.TermRefusal
import app.malgyeol.core.inference.ListedWord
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

    /**
     * 같은 폴더에 같은 단어가 이미 있으면 거기에 합친다. id 가 0 이면 새 단어다.
     *
     * @return 한도를 넘어 넣지 못했으면 그 까닭. 그때는 아무것도 바꾸지 않는다.
     */
    @Transaction
    suspend fun save(term: Term): TermRefusal? {
        val same = idOf(term.text, term.folderId)?.takeIf { it != term.id }
        val heard = same?.let { aliases(it) + term.heard }.orEmpty().ifEmpty { term.heard }.distinct()
        if (heard.size > ListedWord.MAX_READINGS) return TermRefusal(TermRefusal.Reason.TOO_MANY_READINGS, term.text)
        if (same == null && term.id == 0L) refusalOfNew(term.text)?.let { return it }
        val target = when {
            same != null -> same.also { delete(term.id) }
            term.id == 0L -> insert(DictionaryTermEntity(text = term.text, folderId = term.folderId))
            else -> term.id.also { update(it, term.text, term.folderId) }
        }
        deleteAliases(target)
        insertAliases(heard.map { DictionaryAliasEntity(target, it) })
        return null
    }

    /** [save] 하되, 발음이 너무 많으면 넘치는 것만 빼고 넣고 뺀 발음을 알린다. */
    @Transaction
    suspend fun saveFitting(term: Term): List<TermRefusal> {
        val known = idOf(term.text, term.folderId)?.let { aliases(it) }.orEmpty()
        val heard = term.heard - known.toSet()
        val room = (ListedWord.MAX_READINGS - known.size).coerceAtLeast(0)
        return save(term.copy(heard = heard.take(room)))?.let(::listOf)
            ?: heard.drop(room).map { TermRefusal(TermRefusal.Reason.TOO_MANY_READINGS, it) }
    }

    /** 단어장에 없는 단어를 더 넣을 수 없으면 그 까닭. */
    suspend fun refusalOfNew(text: String): TermRefusal? =
        TermRefusal(TermRefusal.Reason.FULL, text).takeIf { count() >= ListedWord.MAX_WORDS }

    @Query("SELECT folder_id FROM recordings WHERE id = :recordingId")
    fun observeFolderOf(recordingId: String): Flow<Long?>

    @Query("DELETE FROM dictionary_terms WHERE id = :id")
    suspend fun delete(id: Long)

    // ---- 위의 묶음 안에서만 쓰는 조각 ----

    @Query("SELECT id FROM dictionary_terms WHERE text = :text AND folder_id IS :folderId ORDER BY id LIMIT 1")
    suspend fun idOf(text: String, folderId: Long?): Long?

    @Query("SELECT text FROM dictionary_aliases WHERE term_id = :termId")
    suspend fun aliases(termId: Long): List<String>

    @Query("SELECT COUNT(*) FROM dictionary_terms")
    suspend fun count(): Int

    @Insert
    suspend fun insert(term: DictionaryTermEntity): Long

    @Query("UPDATE dictionary_terms SET text = :text, folder_id = :folderId WHERE id = :id")
    suspend fun update(id: Long, text: String, folderId: Long?)

    @Query("DELETE FROM dictionary_aliases WHERE term_id = :termId")
    suspend fun deleteAliases(termId: Long)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAliases(aliases: List<DictionaryAliasEntity>)
}
