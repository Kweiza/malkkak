package app.malgyeol.feature.update

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
internal interface UpdateModule {
    @Binds
    fun server(server: GitHubReleases): ReleaseServer
}
