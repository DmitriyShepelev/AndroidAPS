package app.aaps.plugins.main.profile

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import app.aaps.core.data.ue.Action
import app.aaps.core.data.ue.Sources
import app.aaps.core.data.ue.ValueWithUnit
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.UserEntryLogger
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventLocalProfileChanged
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.interfaces.utils.DecimalFormatter
import app.aaps.core.ui.dialogs.OKDialog
import app.aaps.plugins.main.R
import app.aaps.plugins.main.databinding.DialogAdjustBasalPercentageBinding
import dagger.android.support.DaggerDialogFragment
import org.json.JSONArray
import org.json.JSONObject
import java.text.DecimalFormat
import javax.inject.Inject

class AdjustBasalPercentageDialog : DaggerDialogFragment() {

    @Inject lateinit var aapsLogger: AAPSLogger
    @Inject lateinit var rh: ResourceHelper
    @Inject lateinit var profilePlugin: ProfilePlugin
    @Inject lateinit var rxBus: RxBus
    @Inject lateinit var uel: UserEntryLogger
    @Inject lateinit var dateUtil: DateUtil
    @Inject lateinit var decimalFormatter: DecimalFormatter

    private var _binding: DialogAdjustBasalPercentageBinding? = null
    private val binding get() = _binding!!

    private val textWatcher: TextWatcher = object : TextWatcher {
        override fun afterTextChanged(s: Editable) {
            updatePreview()
        }

        override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {}
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        dialog?.window?.requestFeature(android.view.Window.FEATURE_NO_TITLE)
        dialog?.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN)
        isCancelable = true
        dialog?.setCanceledOnTouchOutside(false)

        _binding = DialogAdjustBasalPercentageBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        // Set up the percentage input: range from -100% to +100%, step 1%
        binding.percentageInput.setParams(
            savedInstanceState?.getDouble("percentage") ?: 0.0,
            -100.0,
            100.0,
            1.0,
            DecimalFormat("0"),
            false,
            binding.okcancel.ok,
            textWatcher
        )

        binding.okcancel.ok.setOnClickListener {
            if (submit()) dismiss()
        }
        binding.okcancel.cancel.setOnClickListener { dismiss() }

        updatePreview()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putDouble("percentage", binding.percentageInput.value)
    }

    override fun onStart() {
        super.onStart()
        dialog?.window?.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private fun updatePreview() {
        val currentProfile = profilePlugin.currentProfile() ?: return
        val percentage = binding.percentageInput.value
        val multiplier = 1.0 + (percentage / 100.0)

        val previewBuilder = StringBuilder()

        try {
            val basalArray = currentProfile.basal
            for (i in 0 until basalArray.length()) {
                val entry = basalArray.getJSONObject(i)
                val time = entry.getString("time")
                val currentValue = entry.getDouble("value")
                val newValue = currentValue * multiplier

                previewBuilder.append("$time: ")
                previewBuilder.append(decimalFormatter.to2Decimal(currentValue))
                previewBuilder.append(" → ")
                previewBuilder.append(decimalFormatter.to2Decimal(newValue))
                previewBuilder.append(" U/h\n")
            }
        } catch (e: Exception) {
            previewBuilder.append(rh.gs(R.string.error_loading_basal_values))
        }

        binding.previewText.text = previewBuilder.toString().trimEnd()
    }

    private fun submit(): Boolean {
        val currentProfile = profilePlugin.currentProfile() ?: return false
        val percentage = binding.percentageInput.value.toInt()

        if (percentage == 0) {
            // No change needed
            return true
        }

        val multiplier = 1.0 + (percentage / 100.0)

        activity?.let { activity ->
            val action = if (percentage > 0) {
                rh.gs(R.string.increase_basal_by_percentage, percentage)
            } else {
                rh.gs(R.string.decrease_basal_by_percentage, -percentage)
            }

            OKDialog.showConfirmation(activity, rh.gs(R.string.adjust_basal_by_percentage), action, Runnable {
                try {
                    val basalArray = currentProfile.basal
                    val newBasalArray = JSONArray()

                    for (i in 0 until basalArray.length()) {
                        val entry = basalArray.getJSONObject(i)
                        val newEntry = JSONObject()
                        newEntry.put("time", entry.getString("time"))
                        newEntry.put("timeAsSeconds", entry.getInt("timeAsSeconds"))
                        val currentValue = entry.getDouble("value")
                        val newValue = (currentValue * multiplier * 100).toLong() / 100.0 // Round to 2 decimal places
                        newEntry.put("value", newValue)
                        newBasalArray.put(newEntry)
                    }

                    // Update the profile's basal array
                    currentProfile.basal = newBasalArray

                    // Mark profile as edited
                    profilePlugin.isEdited = true

                    // Log the action
                    uel.log(
                        action = Action.PROFILE_SWITCH,
                        source = Sources.LocalProfile,
                        note = action,
                        listValues = listOf(
                            ValueWithUnit.Percent(percentage),
                            ValueWithUnit.SimpleString(currentProfile.name)
                        )
                    )

                    // Notify the UI to refresh
                    rxBus.send(EventLocalProfileChanged())

                } catch (e: Exception) {
                    aapsLogger.error("Error adjusting basal rates", e)
                }
            })
        }
        return true
    }
}
