package app.aaps.plugins.diabetescopilot

import android.content.Context
import androidx.preference.ListPreference
import androidx.preference.PreferenceFragmentCompat
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.interfaces.resources.ResourceHelper
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DiabetesCopilotPlugin @Inject constructor(
    rh: ResourceHelper,
    aapsLogger: AAPSLogger,
    private val context: Context,
    private val diabetesCopilotService: DiabetesCopilotService
) : PluginBase(
    PluginDescription()
        .mainType(PluginType.GENERAL)
        .fragmentClass(DiabetesCopilotFragment::class.qualifiedName)
        .pluginIcon(app.aaps.core.ui.R.drawable.ic_generic_icon)
        .pluginName(R.string.diabetes_copilot)
        .shortName(R.string.diabetes_copilot_short)
        .description(R.string.diabetes_copilot_description)
        .preferencesId(R.xml.preferences),
    aapsLogger, rh
) {

    override fun preprocessPreferences(preferenceFragment: PreferenceFragmentCompat) {
        super.preprocessPreferences(preferenceFragment)

        // Apply backend URL from preferences before loading models
        val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(context)
        val backendUrl = prefs.getString("diabetes_copilot_backend_url", "") ?: ""
        if (backendUrl.isNotEmpty()) {
            diabetesCopilotService.setBaseUrl(backendUrl)
        }

        val modelPref = preferenceFragment.findPreference<ListPreference>("diabetes_copilot_llm_model")
        
        modelPref?.let { pref ->
            pref.summary = rh.gs(R.string.loading_models)
            pref.isEnabled = false
            
            diabetesCopilotService.getAvailableLLMModels(object : DiabetesCopilotService.LLMModelsCallback {
                override fun onModelsRetrieved(models: List<LLMModel>) {
                    preferenceFragment.activity?.runOnUiThread {
                        val entries = models.map { it.name }.toTypedArray()
                        val entryValues = models.map { it.id }.toTypedArray()
                        
                        pref.entries = entries
                        pref.entryValues = entryValues
                        
                        if (pref.value == null && entryValues.isNotEmpty()) {
                            // Default to gpt-5-mini if available, else first
                            val defaultIndex = models.indexOfFirst { it.id == "gpt-5-mini" }
                            if (defaultIndex >= 0) {
                                pref.value = "gpt-5-mini"
                            } else {
                                pref.setValueIndex(0)
                            }
                        }
                        
                        pref.summary = "%s"
                        pref.isEnabled = true
                    }
                }

                override fun onModelsError(error: String) {
                    preferenceFragment.activity?.runOnUiThread {
                        pref.summary = rh.gs(R.string.error_loading_models)
                        aapsLogger.error(LTag.CORE, "Failed to load LLM models for preferences: $error")
                    }
                }
            })
        }
    }
}
