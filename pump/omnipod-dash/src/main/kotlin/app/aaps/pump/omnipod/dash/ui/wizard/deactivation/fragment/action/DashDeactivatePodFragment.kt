package app.aaps.pump.omnipod.dash.ui.wizard.deactivation.fragment.action

import android.os.Bundle
import android.view.View
import android.widget.Button
import androidx.annotation.IdRes
import app.aaps.pump.omnipod.common.R
import app.aaps.pump.omnipod.common.ui.wizard.deactivation.fragment.action.DeactivatePodFragment
import app.aaps.pump.omnipod.common.ui.wizard.deactivation.viewmodel.action.DeactivatePodViewModel
import app.aaps.pump.omnipod.dash.ui.wizard.deactivation.viewmodel.action.DashDeactivatePodViewModel

class DashDeactivatePodFragment : DeactivatePodFragment() {

    private lateinit var buttonDeactivatePod: Button

    override fun shouldAutoExecuteAction(): Boolean = false

    @IdRes
    override fun getNextPageActionId(): Int? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val deactivatePodViewModel = viewModel as DeactivatePodViewModel

        buttonDeactivatePod = view.findViewById(R.id.omnipod_wizard_button_deactivate_pod)
        // Show the manual Deactivate button only in the truly-idle initial state.
        // After a failure, the inherited Retry/Discard buttons handle re-execution,
        // so we must not also surface a Deactivate button on rotation/recreation.
        if (deactivatePodViewModel.actionResultLiveData.value == null &&
            !deactivatePodViewModel.isActionExecutingLiveData.value!!
        ) {
            buttonDeactivatePod.visibility = View.VISIBLE
        }
        buttonDeactivatePod.setOnClickListener {
            buttonDeactivatePod.visibility = View.GONE
            deactivatePodViewModel.executeAction()
        }

        deactivatePodViewModel.actionResultLiveData.observe(viewLifecycleOwner) { result ->
            if (result?.success == true) {
                activity?.finish()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // A stale wizard (e.g. a second instance opened while the pod was being deactivated)
        // has nothing left to deactivate; close it instead of offering a command that can only fail.
        val deactivatePodViewModel = viewModel as DashDeactivatePodViewModel
        if (deactivatePodViewModel.actionResultLiveData.value == null &&
            deactivatePodViewModel.isActionExecutingLiveData.value != true &&
            !deactivatePodViewModel.hasPodToDeactivate()
        ) {
            activity?.finish()
        }
    }
}
