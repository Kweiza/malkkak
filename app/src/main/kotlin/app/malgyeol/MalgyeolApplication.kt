package app.malgyeol

import android.app.Application
import app.malgyeol.core.common.ApplicationScope
import app.malgyeol.feature.recording.RecordingRecovery
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@HiltAndroidApp
class MalgyeolApplication : Application() {
    @Inject lateinit var recovery: RecordingRecovery
    @Inject @ApplicationScope lateinit var scope: CoroutineScope

    override fun onCreate() {
        super.onCreate()
        scope.launch { recovery.run() }
    }
}
