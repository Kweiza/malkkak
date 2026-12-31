package app.malgyeol.core.document

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.malgyeol.core.ui.NoticeDialog
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

/** 저장할 자리를 고르는 시스템 화면. 종류가 그때그때 달라 기본 제공 계약을 쓰지 못한다. */
internal object PickSaveTarget : ActivityResultContract<Document.Stored, Uri?>() {
    override fun createIntent(context: Context, input: Document.Stored): Intent =
        Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType(input.mimeType).putExtra(Intent.EXTRA_TITLE, input.name)

    /** 취소하면서 주소를 딸려 보내는 파일 앱도 있을 수 있다. 고른 것이 아닌데 열면 그 문서가 비워진다. */
    override fun parseResult(resultCode: Int, intent: Intent?): Uri? = intent?.data.takeIf { resultCode == Activity.RESULT_OK }
}

/** 무엇을 저장할 자리를 고르러 갔는지 앱이 꺼졌다 떠도 기억한다. */
@HiltViewModel
internal class DocumentHostViewModel @Inject constructor(
    private val savedState: SavedStateHandle,
    private val documents: Documents,
) : ViewModel() {
    val state = documents.state

    fun onAsk(ready: SaveState.Ready): Boolean {
        if (!documents.onAsk(ready)) return false
        savedState[ASKED] = AskedDocument(ready.document, at = System.currentTimeMillis()).toBundle()
        return true
    }

    fun onAnswer(target: Uri?) {
        val asked = savedState.remove<Bundle>(ASKED)?.let(AskedDocument::from) ?: return
        documents.onAnswer(asked, target)
    }

    fun acknowledge() = documents.acknowledge()

    override fun onCleared() = documents.onHostGone()

    private companion object {
        const val ASKED = "asked"
    }
}

/**
 * [Documents] 가 굳힌 것을 저장할 자리를 고르게 하고, 결과를 어느 화면에 있든 한 번 알린다. 앱의 뿌리에 하나만 둔다.
 * 저장을 누른 화면에 두면, 고르는 사이에 그 화면이 바뀌었을 때 고른 자리를 받을 곳이 없어 빈 문서만 남는다.
 */
@Composable
fun DocumentHost() {
    val viewModel = hiltViewModel<DocumentHostViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(PickSaveTarget, viewModel::onAnswer)
    LaunchedEffect(state) { (state as? SaveState.Ready)?.let { if (viewModel.onAsk(it)) picker.launch(it.document) } }

    val (title, body) = when (val shown = state) {
        SaveState.Idle, is SaveState.Busy -> return
        SaveState.Saved -> stringResource(R.string.document_saved_title) to stringResource(R.string.document_saved_body)
        SaveState.Failed -> stringResource(R.string.document_failed_title) to stringResource(R.string.document_failed_body)
        SaveState.NotPrepared -> stringResource(R.string.document_failed_title) to stringResource(R.string.document_not_prepared_body)
        is SaveState.Interrupted ->
            stringResource(R.string.document_interrupted_title) to stringResource(R.string.document_interrupted_body, shown.name)
    }
    NoticeDialog(title, body, viewModel::acknowledge)
}
