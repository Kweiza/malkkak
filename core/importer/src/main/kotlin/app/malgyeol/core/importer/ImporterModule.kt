package app.malgyeol.core.importer

import app.malgyeol.core.importer.decode.AudioDecoder
import app.malgyeol.core.importer.decode.MediaAudioDecoder
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
internal interface ImporterModule {
    @Binds
    fun decoder(decoder: MediaAudioDecoder): AudioDecoder

    @Binds
    fun sources(files: ContentSourceFiles): SourceFiles
}
