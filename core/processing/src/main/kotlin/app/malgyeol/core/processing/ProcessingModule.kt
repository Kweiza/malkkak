package app.malgyeol.core.processing

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
internal interface ProcessingModule {
    @Binds fun gate(gate: DeviceGate): ProcessingGate
}
