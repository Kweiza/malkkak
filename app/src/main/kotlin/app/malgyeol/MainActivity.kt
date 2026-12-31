package app.malgyeol

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import app.malgyeol.core.processing.Processing
import app.malgyeol.core.ui.MalgyeolTheme
import app.malgyeol.feature.recording.RecordingRequests
import app.malgyeol.feature.settings.lock.AppLock
import app.malgyeol.feature.settings.lock.LockHost
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var requests: RecordingRequests
    @Inject lateinit var processing: Processing
    @Inject lateinit var lock: AppLock
    @Inject lateinit var work: OngoingWork

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent { MalgyeolTheme { LockHost(lock) { MalgyeolNavigation(requests, work) } } }
    }

    override fun onStart() {
        super.onStart()
        lock.onVisible()
        processing.onAppVisible()
    }

    override fun onStop() {
        super.onStop()
        lock.onHidden()
    }
}
