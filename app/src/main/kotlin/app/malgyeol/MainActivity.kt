package app.malgyeol

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import app.malgyeol.core.processing.Processing
import app.malgyeol.core.ui.MalgyeolTheme
import app.malgyeol.feature.recording.RecordingRequests
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var requests: RecordingRequests
    @Inject lateinit var processing: Processing

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent { MalgyeolTheme { MalgyeolNavigation(requests) } }
    }

    override fun onStart() {
        super.onStart()
        processing.onAppVisible()
    }
}
