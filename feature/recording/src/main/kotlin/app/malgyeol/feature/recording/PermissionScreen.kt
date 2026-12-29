package app.malgyeol.feature.recording

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.malgyeol.core.ui.BackButton

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PermissionScreen(canAskAgain: Boolean, onRequest: () -> Unit, onClose: () -> Unit) {
    Scaffold(topBar = { TopAppBar(title = {}, navigationIcon = { BackButton(onClose) }) }) { insets ->
        Column(
            Modifier.fillMaxSize().padding(insets).padding(horizontal = 28.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(stringResource(R.string.recording_permission_title), style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(12.dp))
            Text(
                stringResource(R.string.recording_permission_body),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(28.dp))
            Button(onRequest, Modifier.fillMaxWidth().height(56.dp)) {
                Text(
                    stringResource(
                        if (canAskAgain) R.string.recording_permission_allow else R.string.recording_permission_settings,
                    ),
                )
            }
        }
    }
}
