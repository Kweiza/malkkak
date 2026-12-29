package app.malgyeol

import app.malgyeol.core.modelmanager.ModelOrigin
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
internal object ModelOriginModule {
    @Provides
    fun origin(): ModelOrigin = ModelOrigin.PUBLIC
}
