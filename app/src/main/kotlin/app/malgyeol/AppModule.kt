package app.malgyeol

import app.malgyeol.core.inference.VerifiedModels
import app.malgyeol.feature.settings.AppEdition
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
internal interface AppModule {
    @Binds
    fun models(models: InstalledVerifiedModels): VerifiedModels

    companion object {
        @Provides
        fun edition() = AppEdition(BuildConfig.VERSION_NAME, BuildConfig.CAN_USE_NETWORK)
    }
}
