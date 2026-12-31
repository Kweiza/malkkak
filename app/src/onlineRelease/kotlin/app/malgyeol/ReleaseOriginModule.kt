package app.malgyeol

import app.malgyeol.feature.update.ReleaseOrigin
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
internal object ReleaseOriginModule {
    @Provides
    fun origin(): ReleaseOrigin = ReleaseOrigin.PUBLIC
}
