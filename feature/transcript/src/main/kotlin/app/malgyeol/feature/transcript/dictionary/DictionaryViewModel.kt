package app.malgyeol.feature.transcript.dictionary

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.malgyeol.core.common.ApplicationScope
import app.malgyeol.core.common.IoDispatcher
import app.malgyeol.core.database.DictionaryFormat
import app.malgyeol.core.database.DictionaryRepository
import app.malgyeol.core.database.EditRunner
import app.malgyeol.core.database.RecordingRepository
import app.malgyeol.core.database.model.Folder
import app.malgyeol.core.database.model.ImportResult
import app.malgyeol.core.database.model.PortableTerm
import app.malgyeol.core.database.model.Term
import app.malgyeol.core.database.model.TermRefusal
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 여러 단어를 한꺼번에 주고받은 결과. */
internal sealed interface FileNotice {
    /** @property isKept 넣지 못한 것을 붙여 넣는 칸에 남겨 두었다. */
    data class Imported(val result: ImportResult, val isKept: Boolean) : FileNotice
    data object Unreadable : FileNotice
    data object Exported : FileNotice
    data object NotWritten : FileNotice
}

@HiltViewModel
internal class DictionaryViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val dictionary: DictionaryRepository,
    recordings: RecordingRepository,
    @param:IoDispatcher private val io: CoroutineDispatcher,
    private val edits: EditRunner,
    @param:ApplicationScope private val appScope: CoroutineScope,
) : ViewModel() {
    /** 읽기 전이면 null. */
    val terms: StateFlow<List<Term>?> = dictionary.observe().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** 전사할 때 다 쓰이지는 않는 단어의 번호와 그 까닭. */
    val unlisted: StateFlow<Map<Long, TermRefusal>> = dictionary.observeUnlisted()
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())
    val folders: StateFlow<List<Folder>> =
        recordings.observeFolders().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val notice = MutableStateFlow<FileNotice?>(null)

    /** 붙여 넣는 중인 글. 얼마나 길지 몰라 화면의 저장 상태에 담지 않는다. */
    val pasted = MutableStateFlow("")

    /** 적었으면 true. 받지 않는 단어이면 [onRefused] 로 그 까닭을 준다. */
    suspend fun save(term: Term, onRefused: (TermRefusal) -> Unit): Boolean {
        val refusals = edits.run { listOfNotNull(dictionary.save(term)) } ?: return false
        refusals.forEach(onRefused)
        return refusals.isEmpty()
    }

    fun delete(id: Long) = edits.launch { dictionary.delete(id) }

    /** 모두 넣었으면 true. 받지 않는 말은 붙여 넣는 칸에 남는다. */
    suspend fun importPasted(terms: List<PortableTerm>): Boolean {
        val text = pasted.value
        return edits.run {
            val result = import(terms)
            // 다 적은 뒤에 치운다. 적지 못했으면 붙여 넣은 글이 그대로 남아 다시 할 수 있다.
            val isKept = pasted.compareAndSet(text, terms.refusedText(result.refusals)) && pasted.value.isNotEmpty()
            notice.value = FileNotice.Imported(result, isKept)
            !isKept
        } == true
    }

    fun importFrom(uri: Uri) = edits.launch {
        val terms = withContext(io) { read(uri) }?.let(DictionaryFormat::readAny)
        notice.value = if (terms.isNullOrEmpty()) FileNotice.Unreadable else FileNotice.Imported(import(terms), isKept = false)
    }

    private suspend fun import(terms: List<PortableTerm>): ImportResult = dictionary.import(terms, System.currentTimeMillis())

    fun exportTo(uri: Uri, format: DictionaryFormat) {
        appScope.launch {
            val text = format.write(dictionary.export())
            notice.value = if (withContext(io) { write(uri, text) }) FileNotice.Exported else FileNotice.NotWritten
        }
    }

    /** 다른 앱이 준 주소라 무엇이든 올 수 있다. 너무 크거나 읽지 못하면 null. */
    private fun read(uri: Uri): String? = try {
        context.contentResolver.openInputStream(uri)?.use { it.readNBytes(MAX_BYTES + 1) }?.takeIf { it.size <= MAX_BYTES }?.decodeToString()
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }

    private fun write(uri: Uri, text: String): Boolean = try {
        context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.encodeToByteArray()) } != null
    } catch (_: IOException) {
        false
    } catch (_: SecurityException) {
        false
    }

    private companion object {
        const val MAX_BYTES = 2 * 1024 * 1024
    }
}
