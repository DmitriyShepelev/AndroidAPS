package app.aaps.pump.omnipod.dash.ui.wizard.deactivation

import app.aaps.pump.omnipod.common.ui.wizard.deactivation.PodDeactivationWizardActivity
import app.aaps.pump.omnipod.dash.R

class DashPodDeactivationWizardActivity : PodDeactivationWizardActivity() {

    override fun getNavigationGraphId(): Int = R.navigation.omnipod_dash_pod_deactivation_wizard_navigation_graph

    override fun getDeactivationStartDestination(): Int = app.aaps.pump.omnipod.common.R.id.deactivatePodFragment

    override fun getActualNumberOfSteps(): Int = 1

    // The deactivation fragment uses index 2; remap to 3 so the only-step shows 100% progress.
    override fun getAdjustedIndex(fragmentIndex: Int): Int = when (fragmentIndex) {
        2    -> 3
        else -> fragmentIndex
    }
}
