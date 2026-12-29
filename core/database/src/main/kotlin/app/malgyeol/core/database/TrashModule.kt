package app.malgyeol.core.database

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
internal interface TrashModule {
    @Binds fun clock(clock: AndroidClock): DeviceClock

    @Binds fun alarm(schedule: TrashSchedule): TrashAlarm
}
