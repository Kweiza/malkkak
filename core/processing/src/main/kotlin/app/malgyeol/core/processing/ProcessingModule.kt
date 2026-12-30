package app.malgyeol.core.processing

import app.malgyeol.core.processing.measure.AndroidDeviceProbe
import app.malgyeol.core.processing.measure.DeviceProbe
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
internal interface ProcessingModule {
    @Binds fun gate(gate: DeviceGate): ProcessingGate

    @Binds fun headStartGate(gate: DeviceHeadStartGate): HeadStartGate

    @Binds fun power(monitor: BatteryPowerMonitor): PowerMonitor

    @Binds fun charger(schedule: ChargingSchedule): ChargerWait
    @Binds fun handover(schedule: QueueSchedule): QueueHandover

    @Binds fun probe(probe: AndroidDeviceProbe): DeviceProbe
}
