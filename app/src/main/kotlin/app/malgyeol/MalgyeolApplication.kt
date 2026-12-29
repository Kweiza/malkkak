package app.malgyeol

import android.app.Application
import app.malgyeol.core.common.ApplicationScope
import app.malgyeol.feature.recording.RecordingRecovery
import dagger.Lazy
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@HiltAndroidApp
class MalgyeolApplication : Application() {
    @Inject lateinit var recovery: Lazy<RecordingRecovery>
    @Inject @ApplicationScope lateinit var scope: CoroutineScope

    override fun onCreate() {
        super.onCreate()
        // 추론 프로세스에서도 이 클래스가 뜬다. 녹음 파일과 DB 는 본체만 만진다.
        if (getProcessName() == packageName) scope.launch { recovery.get().run() }
    }
}
