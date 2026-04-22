package app.aaps.pump.omnipod.common.ui.wizard.activation.fragment.action

import android.os.Bundle
import android.view.View
import androidx.annotation.IdRes
import androidx.fragment.app.viewModels
import androidx.lifecycle.ViewModelProvider
import androidx.navigation.fragment.findNavController
import app.aaps.pump.omnipod.common.R
import app.aaps.pump.omnipod.common.di.OmnipodPluginQualifier
import app.aaps.pump.omnipod.common.ui.wizard.activation.viewmodel.action.InitializePodViewModel
import app.aaps.pump.omnipod.common.ui.wizard.common.viewmodel.ActionViewModelBase
import javax.inject.Inject

class InitializePodFragment : PodActivationActionFragmentBase() {

    @Inject
    @OmnipodPluginQualifier
    lateinit var viewModelFactory: ViewModelProvider.Factory

    private var hasAutoAdvanced = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val vm: InitializePodViewModel by viewModels { viewModelFactory }
        this.viewModel = vm
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        hasAutoAdvanced = savedInstanceState?.getBoolean(KEY_HAS_AUTO_ADVANCED, false) ?: false

        // Auto-advance to cannula insertion when priming succeeds
        (viewModel as ActionViewModelBase).actionResultLiveData.observe(viewLifecycleOwner) { result ->
            if (result?.success == true && !hasAutoAdvanced) {
                hasAutoAdvanced = true
                findNavController().navigate(R.id.action_initializePodFragment_to_attachPodFragment)
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_HAS_AUTO_ADVANCED, hasAutoAdvanced)
    }

    @IdRes
    override fun getNextPageActionId(): Int = R.id.action_initializePodFragment_to_attachPodFragment

    override fun getIndex(): Int = 2

    companion object {
        private const val KEY_HAS_AUTO_ADVANCED = "hasAutoAdvanced"
    }
}