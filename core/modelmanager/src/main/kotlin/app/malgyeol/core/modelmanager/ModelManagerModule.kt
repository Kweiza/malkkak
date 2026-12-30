package app.malgyeol.core.modelmanager

import android.content.Context
import android.os.Build
import app.malgyeol.core.common.ApplicationScope
import app.malgyeol.core.common.EngineSupport
import app.malgyeol.core.common.IoDispatcher
import app.malgyeol.core.common.UrgentWork
import app.malgyeol.core.modelmanager.catalog.ModelCatalog
import app.malgyeol.core.modelmanager.files.ModelStore
import app.malgyeol.core.modelmanager.install.DeviceSpace
import app.malgyeol.core.modelmanager.install.ModelInstaller
import app.malgyeol.core.modelmanager.source.ContentFiles
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope

@Module
@InstallIn(SingletonComponent::class)
internal object ModelManagerModule {
    @Provides
    @Singleton
    fun manager(
        @ApplicationContext context: Context,
        jobs: InstallJobs,
        origin: ModelOrigin,
        urgent: UrgentWork,
        engines: EngineSupport,
        @ApplicationScope scope: CoroutineScope,
        @IoDispatcher io: CoroutineDispatcher,
    ): ModelManager {
        val root = File(context.filesDir, "models")
        val store = ModelStore(root)
        val space = DeviceSpace(context, root)
        return ModelManager(
            ModelCatalog.bundled(Build.SOC_MODEL, engines.canTranscribe()), store, ModelInstaller(store, space, urgent), space, ContentFiles(context), jobs, origin,
            urgent, scope, io,
        )
    }

    @Provides
    fun installedModels(manager: ModelManager): InstalledModels = manager

    @Provides
    fun downloads(manager: ModelManager): ModelDownloads = manager
}
