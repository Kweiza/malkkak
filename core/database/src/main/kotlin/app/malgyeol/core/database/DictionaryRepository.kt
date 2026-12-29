package app.malgyeol.core.database

import app.malgyeol.core.common.text.tidy
import app.malgyeol.core.database.dao.TermRow
import app.malgyeol.core.database.model.PortableTerm
import app.malgyeol.core.database.model.Term
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/** 사용자 용어 사전. 전사 모델에는 전하지 않는다(엔진이 받지 않는다). 다 받아 적은 글을 고칠 때만 쓴다. */
@Singleton
class DictionaryRepository @Inject constructor(
    private val database: MalgyeolDatabase,
    private val recordings: RecordingRepository,
) {
    private val dao = database.dictionary()

    fun observe(): Flow<List<Term>> = dao.observe().map { rows -> rows.map(TermRow::toModel) }

    /** id 가 0 이면 새로 넣는다. 같은 폴더에 같은 용어가 있으면 합친다. */
    suspend fun save(term: Term) {
        val text = term.text.tidy()
        if (text.isEmpty()) return
        dao.save(term.id, text, term.heard.map { it.tidy() }.filter { it.isNotEmpty() && it != text }.distinct(), term.folderId)
    }

    suspend fun delete(id: Long) = dao.delete(id)

    suspend fun export(): List<PortableTerm> {
        val folders = recordings.observeFolders().first().associate { it.id to it.name }
        return observe().first().map { PortableTerm(it.text, it.heard, it.folderId?.let(folders::get)) }
    }

    /** 있던 용어는 지우지 않고 더한다. 모르는 폴더 이름이면 그 폴더를 만들어, 다른 녹음에까지 쓰이지 않게 한다. */
    suspend fun import(terms: List<PortableTerm>, now: Long) {
        for (term in terms) {
            val folder = term.folder?.takeIf { it.isNotBlank() }?.let { recordings.createFolder(it, now) }
            save(Term(id = 0, term.text, term.heard, folder))
        }
    }
}

private fun TermRow.toModel() = Term(term.id, term.text, aliases.map { it.text }, term.folderId)
