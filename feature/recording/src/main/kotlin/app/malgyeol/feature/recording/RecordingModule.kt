package app.malgyeol.feature.recording

import app.malgyeol.core.audio.recorder.Recorder
import app.malgyeol.core.processing.Processing
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
internal interface RecordingModule {
    @Binds
    fun recorder(coordinator: RecordingCoordinator): Recorder

    companion object {
        /** 녹음하면서 미리 하던 전사를 잇는다. */
        @Provides
        fun afterRecovery(processing: Processing) = AfterRecovery(processing::decideHeadStarts)
    }
}
