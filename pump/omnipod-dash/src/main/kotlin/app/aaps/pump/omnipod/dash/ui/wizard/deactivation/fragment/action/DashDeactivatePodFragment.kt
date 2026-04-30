package app.aaps.pump.omnipod.dash.ui.wizard.deactivation.fragment.action

import android.os.Bundle
import android.view.View
import android.widget.Button
import androidx.annotation.IdRes
import app.aaps.pump.omnipod.common.R
import app.aaps.pump.omnipod.common.ui.wizard.deactivation.fragment.action.DeactivatePodFragment
import app.aaps.pump.omnipod.common.ui.wizard.deactivation.viewmodel.action.DeactivatePodViewModel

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
}
