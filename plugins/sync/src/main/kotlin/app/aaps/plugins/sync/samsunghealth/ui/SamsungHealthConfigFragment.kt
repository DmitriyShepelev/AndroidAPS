package app.aaps.plugins.sync.samsunghealth.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import app.aaps.plugins.sync.samsunghealth.config.SamsungHealthConfig
import app.aaps.plugins.sync.samsunghealth.models.SamsungHealthDataType
import dagger.android.support.AndroidSupportInjection
import javax.inject.Inject

/**
 * Configuration fragment for Samsung Health data type preferences
 * Allows users to enable/disable individual data types
 */
class SamsungHealthConfigFragment : Fragment() {
    
    @Inject
    lateinit var samsungHealthConfig: SamsungHealthConfig
    
    private lateinit var dataTypesLayout: LinearLayout
    
    private val dataTypeCheckboxes = mutableMapOf<SamsungHealthDataType, CheckBox>()
    
    override fun onCreate(savedInstanceState: Bundle?) {
        AndroidSupportInjection.inject(this)
        super.onCreate(savedInstanceState)
    }
    
    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        // Create a simple linear layout programmatically since we don't have the R class
        val view = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 32, 32, 32)
        }
        
        // Add title
        val titleView = TextView(context).apply {
            text = "Samsung Health Data Types"
            textSize = 24f
            setTypeface(null, android.graphics.Typeface.BOLD)
            gravity = android.view.Gravity.CENTER
            setPadding(0, 0, 0, 32)
        }
        view.addView(titleView)
        
        // Add description
        val descriptionView = TextView(context).apply {
            text = "Configure which Samsung Health data types to sync with Nightscout."
            textSize = 14f
            setPadding(0, 0, 0, 32)
        }
        view.addView(descriptionView)
        
        // Add global controls
        val controlsLayout = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, 32)
        }
        
        val enableAllButton = Button(context).apply {
            text = "Enable All"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(0, 0, 16, 0)
            }
            setOnClickListener { enableAllDataTypes() }
        }
        controlsLayout.addView(enableAllButton)
        
        val disableAllButton = Button(context).apply {
            text = "Disable All"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(16, 0, 0, 0)
            }
            setOnClickListener { disableAllDataTypes() }
        }
        controlsLayout.addView(disableAllButton)
        
        view.addView(controlsLayout)
        
        // Add reset button
        val resetButton = Button(context).apply {
            text = "Reset to Defaults"
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                setMargins(0, 0, 0, 32)
            }
            setOnClickListener { resetToDefaults() }
        }
        view.addView(resetButton)
        
        // Initialize data types layout
        dataTypesLayout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFFF5F5F5.toInt())
            setPadding(32, 32, 32, 32)
        }
        view.addView(dataTypesLayout)
        
        setupDataTypes()
        
        return view
    }
    
    private fun setupDataTypes() {
        // Clear existing views
        dataTypesLayout.removeAllViews()
        dataTypeCheckboxes.clear()
        
        // Create data type checkboxes
        SamsungHealthDataType.values().forEach { dataType ->
            val checkbox = createDataTypeCheckbox(dataType)
            dataTypeCheckboxes[dataType] = checkbox
            dataTypesLayout.addView(checkbox)
        }
        
        // Update checkbox states based on current configuration
        updateCheckboxStates()
    }
    
    private fun createDataTypeCheckbox(dataType: SamsungHealthDataType): CheckBox {
        val checkbox = CheckBox(context)
        checkbox.text = "${dataType.displayName}\n${dataType.description}"
        checkbox.isChecked = samsungHealthConfig.isDataTypeEnabled(dataType)
        
        checkbox.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked) {
                samsungHealthConfig.enableDataType(dataType)
            } else {
                samsungHealthConfig.disableDataType(dataType)
            }
        }
        
        return checkbox
    }
    
    // Controls are now set up in onCreateView
    
    private fun enableAllDataTypes() {
        samsungHealthConfig.enableAllDataTypes()
        updateCheckboxStates()
    }
    
    private fun disableAllDataTypes() {
        samsungHealthConfig.disableAllDataTypes()
        updateCheckboxStates()
    }
    
    private fun resetToDefaults() {
        samsungHealthConfig.resetToDefaults()
        updateCheckboxStates()
    }
    
    private fun updateCheckboxStates() {
        dataTypeCheckboxes.forEach { (dataType, checkbox) ->
            checkbox.isChecked = samsungHealthConfig.isDataTypeEnabled(dataType)
        }
    }
}
