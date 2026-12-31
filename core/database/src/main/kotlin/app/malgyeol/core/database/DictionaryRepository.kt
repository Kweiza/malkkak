package app.malgyeol.core.database

import androidx.room3.withWriteTransaction
import app.malgyeol.core.common.text.TermRule
import app.malgyeol.core.database.dao.TermRow
import app.malgyeol.core.database.model.ImportResult
import app.malgyeol.core.database.model.PortableTerm
import app.malgyeol.core.database.model.Term
import app.malgyeol.core.database.model.TermRefusal
import app.malgyeol.core.database.model.draftOf
import app.malgyeol.core.database.model.listedFor
import app.malgyeol.core.database.model.refusalOf
import app.malgyeol.core.database.model.toTermText
import app.malgyeol.core.database.model.whyUnlisted
import app.malgyeol.core.inference.ListedWord
import app.malgyeol.core.inference.ListedWordCheck
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/** 자주 쓰는 단어. 새로 전사할 때 엔진에 주고, 이미 전사한 글을 고칠 때도 쓴다. */
@Singleton
class DictionaryRepository @Inject constructor(
    private val database: MalgyeolDatabase,
    private val recordings: RecordingRepository,
    private val check: ListedWordCheck,
) {
    private val dao = database.dictionary()

    fun observe(): Flow<List<Term>> = dao.observe().map { rows -> rows.map(TermRow::toModel) }

    /** 넣어 두었지만 전사할 때 다 쓰이지는 않는 단어의 번호와 그 까닭. */
    fun observeUnlisted(): Flow<Map<Long, TermRefusal>> =
        observe().map { terms -> buildMap { for (term in terms) term.whyUnlisted(check)?.let { put(term.id, it) } } }

    /** 이 녹음을 받아 적을 때 엔진에 줄 단어. */
    fun observeListed(recordingId: String): Flow<List<ListedWord>> =
        combine(observe(), dao.observeFolderOf(recordingId)) { terms, folderId -> terms.listedFor(folderId, check) }

    suspend fun listedFor(recordingId: String): List<ListedWord> = observeListed(recordingId).first()

    /** 글에서 고친 [fixes] 가운데 이 폴더의 단어장에 넣을 만한 첫째 것. 적지는 않는다. 사람이 보고 [save] 한다. */
    suspend fun draftOf(fixes: List<TermRule>, folderId: Long?): Term? {
        if (fixes.isEmpty()) return null
        val terms = observe().first()
        return fixes.firstNotNullOfOrNull { terms.draftOf(it, folderId, check) }
    }

    /**
     * id 가 0 이면 새로 넣는다. 같은 폴더에 같은 단어가 있으면 합친다.
     *
     * @return 넣지 못했으면 그 까닭.
     */
    suspend fun save(term: Term): TermRefusal? {
        val tidy = term.tidied()
        val refusal = check.refusalOf(tidy.text) ?: tidy.heard.firstNotNullOfOrNull(check::refusalOf)
        return refusal ?: dao.save(tidy)
    }

    suspend fun delete(id: Long) = dao.delete(id)

    suspend fun export(): List<PortableTerm> {
        val folders = recordings.observeFolders().first().associate { it.id to it.name }
        return observe().first().map { PortableTerm(it.text, it.heard, it.folderId?.let(folders::get)) }
    }

    /** 있던 단어는 지우지 않고 더한다. 모르는 폴더 이름이면 그 폴더를 만들어, 다른 녹음에까지 쓰이지 않게 한다. */
    suspend fun import(terms: List<PortableTerm>, now: Long): ImportResult {
        val refusals = mutableListOf<TermRefusal>()
        fun accepts(text: String): Boolean = check.refusalOf(text)?.also(refusals::add) == null
        val accepted = terms.map { it to Term(id = 0, it.text, it.heard, folderId = null).tidied() }
            .filter { (_, term) -> accepts(term.text) }
            .map { (source, term) -> source to term.copy(heard = term.heard.filter(::accepts)) }
        val full = database.withWriteTransaction { accepted.flatMap { (source, term) -> saveIn(source.folder, term, now) } }
        return ImportResult(accepted.size - full.count { it.reason == TermRefusal.Reason.FULL }, refusals + full)
    }

    /** 없던 폴더는 거기에 단어를 넣을 수 있을 때만 만든다. 먼저 만들면 단어장이 가득 찼을 때 빈 폴더가 남는다. */
    private suspend fun saveIn(folder: String?, term: Term, now: Long): List<TermRefusal> {
        val name = folder?.takeIf { it.isNotBlank() } ?: return dao.saveFitting(term)
        val folderId = recordings.folderIdOf(name)
        if (folderId == null) dao.refusalOfNew(term.text)?.let { return listOf(it) }
        return dao.saveFitting(term.copy(folderId = folderId ?: recordings.createFolder(name, now)))
    }

    private fun Term.tidied(): Term {
        val tidy = text.toTermText()
        return copy(text = tidy, heard = heard.map { it.toTermText() }.filter { it.isNotEmpty() && it != tidy }.distinct())
    }
}

private fun TermRow.toModel() = Term(term.id, term.text, aliases.map { it.text }, term.folderId)
