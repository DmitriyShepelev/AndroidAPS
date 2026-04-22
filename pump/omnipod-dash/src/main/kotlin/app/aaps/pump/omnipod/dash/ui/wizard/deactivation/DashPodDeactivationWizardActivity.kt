package app.aaps.pump.omnipod.dash.ui.wizard.deactivation

import app.aaps.pump.omnipod.common.ui.wizard.deactivation.PodDeactivationWizardActivity

class DashPodDeactivationWizardActivity : PodDeactivationWizardActivity() {

    override fun getDeactivationStartDestination(): Int = app.aaps.pump.omnipod.common.R.id.deactivatePodFragment

    override fun getActualNumberOfSteps(): Int = 2
}
