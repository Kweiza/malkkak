package app.malgyeol.feature.recording

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import app.malgyeol.core.ui.AskPage
import app.malgyeol.core.ui.BackButton

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PermissionScreen(canAskAgain: Boolean, onRequest: () -> Unit, onClose: () -> Unit) {
    Scaffold(topBar = { TopAppBar(title = {}, navigationIcon = { BackButton(onClose) }) }) { insets ->
        AskPage(
            title = stringResource(R.string.recording_permission_title),
            body = stringResource(if (canAskAgain) R.string.recording_permission_body else R.string.recording_permission_settings_body),
            action = stringResource(if (canAskAgain) R.string.recording_permission_allow else R.string.recording_permission_settings),
            onAction = onRequest,
            modifier = Modifier.padding(insets),
        )
    }
}
