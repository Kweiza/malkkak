package app.malgyeol.feature.settings.models

import app.malgyeol.core.modelmanager.InstallJobs
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
internal interface ModelsModule {
    @Binds
    fun jobs(jobs: ModelInstallJobs): InstallJobs

    @Binds
    fun connection(connection: DeviceConnection): DownloadConnection

    @Binds
    fun wish(wish: SavedOptionalModelWish): OptionalModelWish
}
