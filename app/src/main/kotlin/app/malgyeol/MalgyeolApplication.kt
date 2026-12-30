package app.malgyeol

import android.app.Application
import app.malgyeol.core.common.ApplicationScope
import app.malgyeol.core.common.SpareSpace
import app.malgyeol.core.database.Trash
import app.malgyeol.core.document.TemporaryDocuments
import app.malgyeol.core.importer.ImportQueue
import app.malgyeol.core.processing.Processing
import app.malgyeol.feature.recording.RecordingRecovery
import dagger.Lazy
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@HiltAndroidApp
class MalgyeolApplication : Application() {
    @Inject lateinit var recovery: Lazy<RecordingRecovery>
    @Inject lateinit var trash: Lazy<Trash>
    @Inject lateinit var spare: Lazy<SpareSpace>
    @Inject lateinit var processing: Lazy<Processing>
    @Inject lateinit var imports: Lazy<ImportQueue>
    @Inject lateinit var documents: Lazy<TemporaryDocuments>
    @Inject @ApplicationScope lateinit var scope: CoroutineScope

    override fun onCreate() {
        super.onCreate()
        // 추론 프로세스에서도 이 클래스가 뜬다. 녹음 파일과 DB 는 본체만 만진다.
        if (getProcessName() != packageName) return
        scope.launch {
            // 지우다 만 것과 끝맺지 못한 녹음을 먼저 정리한 뒤에 날짜를 본다.
            recovery.get().run()
            trash.get().deleteExpired()
            spare.get().take()
            recovery.get().watch()
        }
        scope.launch { processing.get().decideWhenModelIsReady() }
        scope.launch { imports.get().clearLeftovers() }
        scope.launch { documents.get().clearOld() }
    }
}
