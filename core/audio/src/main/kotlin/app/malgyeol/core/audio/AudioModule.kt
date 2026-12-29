package app.malgyeol.core.audio

import android.content.Context
import app.malgyeol.core.audio.capture.StorageProbe
import app.malgyeol.core.audio.capture.VolumeStorageProbe
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
internal object AudioModule {
    @Provides
    fun storageProbe(@ApplicationContext context: Context): StorageProbe = VolumeStorageProbe(context.filesDir)
}
