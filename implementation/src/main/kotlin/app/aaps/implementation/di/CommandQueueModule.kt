package app.aaps.implementation.di

import app.aaps.implementation.queue.CommandQueueImplementation
import app.aaps.implementation.queue.CommandQueueName
import app.aaps.implementation.queue.QueueWorker
import app.aaps.implementation.queue.commands.CommandBolus
import app.aaps.implementation.queue.commands.CommandCancelExtendedBolus
import app.aaps.implementation.queue.commands.CommandCancelTempBasal
import app.aaps.implementation.queue.commands.CommandCustomCommand
import app.aaps.implementation.queue.commands.CommandExtendedBolus
import app.aaps.implementation.queue.commands.CommandLoadTDDs
import app.aaps.implementation.queue.commands.CommandReadStatus
import app.aaps.implementation.queue.commands.CommandSMBBolus
import app.aaps.implementation.queue.commands.CommandSetProfile
import app.aaps.implementation.queue.commands.CommandTempBasalAbsolute
import app.aaps.implementation.queue.commands.CommandTempBasalPercent
import dagger.Module
import dagger.Provides
import dagger.android.ContributesAndroidInjector

@Module(
    includes = [
        CommandQueueModule.Bindings::class
    ]
)

open class CommandQueueModule {

    @Suppress("unused")
    @Module
    interface Bindings {

        @ContributesAndroidInjector fun queueWorkerInjector(): QueueWorker
        @ContributesAndroidInjector fun commandQueueInjector(): CommandQueueImplementation
        @ContributesAndroidInjector fun commandBolusInjector(): CommandBolus
        @ContributesAndroidInjector fun commandCancelExtendedBolusInjector(): CommandCancelExtendedBolus
        @ContributesAndroidInjector fun commandCancelTempBasalInjector(): CommandCancelTempBasal
        @ContributesAndroidInjector fun commandExtendedBolusInjector(): CommandExtendedBolus
        @ContributesAndroidInjector fun commandLoadTDDsInjector(): CommandLoadTDDs
        @ContributesAndroidInjector fun commandReadStatusInjector(): CommandReadStatus
        @ContributesAndroidInjector fun commandSetProfileInjector(): CommandSetProfile
        @ContributesAndroidInjector fun commandCommandSMBBolusInjector(): CommandSMBBolus
        @ContributesAndroidInjector fun commandTempBasalAbsoluteInjector(): CommandTempBasalAbsolute
        @ContributesAndroidInjector fun commandTempBasalPercentInjector(): CommandTempBasalPercent
        @ContributesAndroidInjector fun commandCustomCommandInjector(): CommandCustomCommand
    }

    @Provides
    fun commandQueueJobName(): CommandQueueName = CommandQueueName("CommandQueue")
}