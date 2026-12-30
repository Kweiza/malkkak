package app.malgyeol.core.engine

import app.malgyeol.core.common.EngineSupport
import app.malgyeol.core.inference.DiarizationEngine
import app.malgyeol.core.inference.ListedWordCheck
import app.malgyeol.core.inference.NpuChecks
import app.malgyeol.core.inference.SpeakerAttributor
import app.malgyeol.core.inference.TranscriptionEngine
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
internal interface EngineModule {
    @Binds fun transcription(engine: RemoteTranscriptionEngine): TranscriptionEngine
    @Binds fun npuChecks(book: NpuCheckBook): NpuChecks
    @Binds fun diarization(engine: RemoteDiarizationEngine): DiarizationEngine
    @Binds fun attribution(attributor: NativeSpeakerAttributor): SpeakerAttributor
    @Binds fun listedWords(check: NativeListedWordCheck): ListedWordCheck
    @Binds fun support(support: NativeEngineSupport): EngineSupport
}
