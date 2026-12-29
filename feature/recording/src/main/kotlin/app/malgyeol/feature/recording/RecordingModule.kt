package app.malgyeol.feature.recording

import app.malgyeol.core.audio.recorder.Recorder
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
internal interface RecordingModule {
    @Binds
    fun recorder(coordinator: RecordingCoordinator): Recorder
}
