package app.malgyeol

import app.malgyeol.core.audio.recorder.Recorder
import app.malgyeol.core.audio.recorder.isBusy
import app.malgyeol.core.inference.VerifiedModels
import app.malgyeol.core.modelmanager.UrgentWork
import app.malgyeol.feature.settings.AppEdition
import dagger.Binds
import dagger.Lazy
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map

@Module
@InstallIn(SingletonComponent::class)
internal interface AppModule {
    @Binds
    fun models(models: InstalledVerifiedModels): VerifiedModels

    companion object {
        @Provides
        fun edition() = AppEdition(BuildConfig.VERSION_NAME, BuildConfig.CAN_USE_NETWORK)

        /**
         * 녹음이 먼저다. 처리기가 비켜 주는 것과 같은 신호다.
         *
         * 녹음기는 끝난 녹음을 처리기에 넘기고 처리기는 모델 관리에 기대므로, 녹음기는 신호를 볼 때에야 꺼낸다.
         */
        @Provides
        fun urgentWork(recorder: Lazy<Recorder>) = UrgentWork(flow { emitAll(recorder.get().state.map { it.isBusy }) })
    }
}
