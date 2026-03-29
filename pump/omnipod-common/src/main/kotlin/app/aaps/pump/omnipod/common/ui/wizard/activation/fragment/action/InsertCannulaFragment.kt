package app.aaps.pump.omnipod.common.ui.wizard.activation.fragment.action

import android.os.Bundle
import android.view.View
import androidx.fragment.app.viewModels
import androidx.lifecycle.ViewModelProvider
import app.aaps.pump.omnipod.common.di.OmnipodPluginQualifier
import app.aaps.pump.omnipod.common.ui.wizard.activation.viewmodel.action.InsertCannulaViewModel
import app.aaps.pump.omnipod.common.ui.wizard.common.viewmodel.ActionViewModelBase
import javax.inject.Inject

class InsertCannulaFragment : PodActivationActionFragmentBase() {

    @Inject
    @OmnipodPluginQualifier
    lateinit var viewModelFactory: ViewModelProvider.Factory

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val vm: InsertCannulaViewModel by viewModels { viewModelFactory }
        this.viewModel = vm
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        // Auto-close wizard when cannula insertion succeeds
        (viewModel as ActionViewModelBase).actionResultLiveData.observe(viewLifecycleOwner) { result ->
            if (result?.success == true) {
                activity?.finish()
            }
        }
    }

    override fun getNextPageActionId(): Int? = null

    override fun getIndex(): Int = 4
}