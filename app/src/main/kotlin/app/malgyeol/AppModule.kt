package app.malgyeol

import app.malgyeol.core.inference.DiarizationEngine
import app.malgyeol.core.inference.EngineProvider
import app.malgyeol.core.inference.NotIncludedEngineProvider
import app.malgyeol.core.inference.TranscriptionEngine
import app.malgyeol.feature.settings.AppEdition
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
internal object AppModule {
    @Provides
    fun edition() = AppEdition(BuildConfig.VERSION_NAME, BuildConfig.CAN_USE_NETWORK)

    // 엔진 모듈이 들어오면 아래 둘만 바꾼다. 화면은 availability 를 보고 스스로 달라진다.

    @Provides
    @Singleton
    fun transcription(): EngineProvider<TranscriptionEngine> = NotIncludedEngineProvider()

    @Provides
    @Singleton
    fun diarization(): EngineProvider<DiarizationEngine> = NotIncludedEngineProvider()
}
