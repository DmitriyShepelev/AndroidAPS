package app.aaps.pump.omnipod.common.ui.wizard.activation

import android.os.Bundle
import androidx.annotation.IdRes
import app.aaps.core.utils.extensions.safeGetSerializableExtra
import app.aaps.pump.omnipod.common.R
import app.aaps.pump.omnipod.common.ui.wizard.common.activity.OmnipodWizardActivityBase

abstract class PodActivationWizardActivity : OmnipodWizardActivityBase() {
    companion object {

        const val KEY_TYPE = "wizardType"
        const val KEY_START_DESTINATION = "startDestination"
    }

    enum class Type {
        SHORT,
        LONG
    }

    @IdRes
    protected var startDestination: Int = R.id.startPodActivationFragment

    protected open fun getLongFlowStartDestination(): Int = R.id.startPodActivationFragment

    protected open fun getShortFlowStartDestination(): Int = R.id.attachPodFragment

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContentView(R.layout.omnipod_common_pod_activation_wizard_activity)

        title = getString(R.string.omnipod_common_pod_management_button_activate_pod)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.setDisplayShowHomeEnabled(true)

        startDestination = savedInstanceState?.getInt(KEY_START_DESTINATION, getLongFlowStartDestination())
            ?: if (intent.safeGetSerializableExtra(KEY_TYPE, Type::class.java) == Type.LONG) {
                getLongFlowStartDestination()
            } else {
                getShortFlowStartDestination()
            }

        applyStartDestination(startDestination)
    }

    protected open fun getNavigationGraphId(): Int = R.navigation.omnipod_common_pod_activation_wizard_navigation_graph

    private fun applyStartDestination(@IdRes startDestination: Int) {
        this.startDestination = startDestination
        val navController = getNavController()
        val navInflater = navController.navInflater
        val graph = navInflater.inflate(getNavigationGraphId())
        graph.setStartDestination(startDestination)
        navController.graph = graph
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_START_DESTINATION, startDestination)
    }

    override fun getTotalDefinedNumberOfSteps(): Int = 4

    override fun getActualNumberOfSteps(): Int {
        if (startDestination == getShortFlowStartDestination()) {
            return 2
        }
        return 4
    }

}