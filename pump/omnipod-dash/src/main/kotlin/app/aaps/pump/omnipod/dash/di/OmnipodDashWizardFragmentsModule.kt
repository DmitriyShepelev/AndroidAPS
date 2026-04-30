package app.aaps.pump.omnipod.dash.di

import app.aaps.pump.omnipod.common.di.FragmentScope
import app.aaps.pump.omnipod.dash.ui.wizard.deactivation.fragment.action.DashDeactivatePodFragment
import dagger.Module
import dagger.android.ContributesAndroidInjector

@Suppress("unused")
@Module
abstract class OmnipodDashWizardFragmentsModule {

    @FragmentScope
    @ContributesAndroidInjector
    internal abstract fun contributesDashDeactivatePodFragment(): DashDeactivatePodFragment
}
