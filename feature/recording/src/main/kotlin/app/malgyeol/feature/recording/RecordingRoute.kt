package app.malgyeol.feature.recording

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.malgyeol.core.audio.recorder.RecorderState

/** 권한을 받는 동안의 자리. 저장해 두어 화면이 돌아가도 두 번 묻지 않는다. */
private enum class Permission { UNASKED, ASKING, DENIED, GRANTED }

/**
 * 녹음 단추를 눌러 왔으면([RecordingRequests]) 녹음을 시작하고, 이미 녹음 중이면 그 녹음을 보여 준다.
 *
 * 둘 다 아니면 닫는다. 녹음하던 프로세스가 죽고 화면만 되살아났거나, 단추가 아닌 길로 열린 경우다.
 */
@Composable
fun RecordingRoute(onClose: () -> Unit, viewModel: RecordingViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val recorder = viewModel.recorder
    val state by recorder.state.collectAsStateWithLifecycle()
    var permission by rememberSaveable { mutableStateOf(Permission.UNASKED) }
    var folderId by rememberSaveable { mutableStateOf<Long?>(null) }

    val launcher = rememberLauncherForActivityResult(RequestMultiplePermissions()) { results ->
        // 알림 권한은 없어도 녹음한다. 상태 표시줄 표시만 줄어든다.
        permission = if (results[Manifest.permission.RECORD_AUDIO] == true) Permission.GRANTED else Permission.DENIED
        if (permission == Permission.GRANTED) recorder.start(folderId)
    }
    val ask = {
        permission = Permission.ASKING
        launcher.launch(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS))
    }

    LaunchedEffect(Unit) {
        val request = viewModel.requests.take()
        when {
            state !is RecorderState.Idle -> permission = Permission.GRANTED
            permission == Permission.ASKING || permission == Permission.DENIED -> Unit
            request == null -> onClose()
            else -> {
                folderId = request.folderId
                ask()
            }
        }
    }
    // 설정에서 권한을 켜고 돌아온 경우.
    LifecycleResumeEffect(permission) {
        if (permission == Permission.DENIED && context.canRecord()) {
            permission = Permission.GRANTED
            recorder.start(folderId)
        }
        onPauseOrDispose {}
    }

    if (permission == Permission.DENIED) {
        val canAskAgain = activity?.shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO) == true
        PermissionScreen(
            canAskAgain = canAskAgain,
            onRequest = { if (canAskAgain) ask() else context.openAppSettings() },
            onClose = onClose,
        )
        return
    }
    if (permission != Permission.GRANTED && state is RecorderState.Idle && !context.canRecord()) {
        // 시스템이 권한을 묻는 동안. 아직 녹음하지 않는데 멈춘 시계를 보이면 고장처럼 보인다.
        Surface(Modifier.fillMaxSize()) {}
        return
    }
    val meter by recorder.meter.collectAsStateWithLifecycle()
    val markers by viewModel.markers.collectAsStateWithLifecycle()
    val microphones by viewModel.microphones.collectAsStateWithLifecycle()
    val hasTrash by viewModel.hasTrash.collectAsStateWithLifecycle()
    RecordingScreen(state as? RecorderState.Active, meter, markers, microphones, hasTrash, recorder, viewModel::saveMemo, onClose)
}

private fun Context.canRecord() =
    checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

private fun Context.openAppSettings() = startActivity(
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)),
)
