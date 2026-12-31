package app.malgyeol

import android.content.Context
import app.malgyeol.core.modelmanager.ModelOrigin
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent

/**
 * 시험할 때만 다른 서버에서 받게 한다. 어디서 받든 고정한 해시와 다르면 설치되지 않는다.
 */
@Module
@InstallIn(SingletonComponent::class)
internal object ModelOriginModule {
    @Provides
    fun origin(@ApplicationContext context: Context): ModelOrigin =
        context.testOrigin("model_origin")?.let(::ModelOrigin) ?: ModelOrigin.PUBLIC
}
