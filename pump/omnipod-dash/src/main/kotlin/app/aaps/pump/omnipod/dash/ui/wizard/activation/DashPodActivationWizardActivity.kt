package app.aaps.pump.omnipod.dash.ui.wizard.activation

import android.os.Bundle
import app.aaps.core.interfaces.pump.BlePreCheck
import app.aaps.pump.omnipod.common.ui.wizard.activation.PodActivationWizardActivity
import app.aaps.pump.omnipod.dash.R
import javax.inject.Inject

class DashPodActivationWizardActivity : PodActivationWizardActivity() {

    @Inject lateinit var blePreCheck: BlePreCheck

    override fun getNavigationGraphId(): Int = R.navigation.omnipod_dash_pod_activation_wizard_navigation_graph

    override fun getLongFlowStartDestination(): Int = app.aaps.pump.omnipod.common.R.id.initializePodFragment

    override fun getShortFlowStartDestination(): Int = app.aaps.pump.omnipod.common.R.id.insertCannulaFragment

    override fun getTotalDefinedNumberOfSteps(): Int = 2

    override fun getActualNumberOfSteps(): Int =
        if (startDestination == app.aaps.pump.omnipod.common.R.id.insertCannulaFragment) 1 else 2

    // Remap non-contiguous fragment indices (2, 4) to sequential (1, 2)
    override fun getAdjustedIndex(fragmentIndex: Int): Int = when (fragmentIndex) {
        2 -> 1  // InitializePodFragment
        4 -> 2  // InsertCannulaFragment
        else -> fragmentIndex
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        blePreCheck.prerequisitesCheck(this)
    }
}
