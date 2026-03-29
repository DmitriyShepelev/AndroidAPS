package app.aaps.plugins.diabetescopilot.di

import app.aaps.plugins.diabetescopilot.DiabetesCopilotFragment
import dagger.Module
import dagger.android.ContributesAndroidInjector

@Module
@Suppress("unused")
abstract class DiabetesCopilotModule {

    @ContributesAndroidInjector
    abstract fun contributesDiabetesCopilotFragment(): DiabetesCopilotFragment
}
