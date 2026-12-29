package app.malgyeol.feature.transcript.dictionary

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.malgyeol.core.common.ApplicationScope
import app.malgyeol.core.common.IoDispatcher
import app.malgyeol.core.database.DictionaryFormat
import app.malgyeol.core.database.DictionaryRepository
import app.malgyeol.core.database.RecordingRepository
import app.malgyeol.core.database.model.Folder
import app.malgyeol.core.database.model.Term
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 사전 파일을 주고받은 결과. */
internal sealed interface FileNotice {
    data class Imported(val count: Int) : FileNotice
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
    @param:ApplicationScope private val appScope: CoroutineScope,
) : ViewModel() {
    /** 읽기 전이면 null. */
    val terms: StateFlow<List<Term>?> = dictionary.observe().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val folders: StateFlow<List<Folder>> =
        recordings.observeFolders().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val notice = MutableStateFlow<FileNotice?>(null)

    fun save(term: Term) {
        appScope.launch { dictionary.save(term) }
    }

    fun delete(id: Long) {
        appScope.launch { dictionary.delete(id) }
    }

    fun importFrom(uri: Uri) {
        appScope.launch {
            val terms = withContext(io) { read(uri) }?.let(DictionaryFormat::readAny)
            if (terms != null) dictionary.import(terms, System.currentTimeMillis())
            notice.value = if (terms == null) FileNotice.Unreadable else FileNotice.Imported(terms.size)
        }
    }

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
