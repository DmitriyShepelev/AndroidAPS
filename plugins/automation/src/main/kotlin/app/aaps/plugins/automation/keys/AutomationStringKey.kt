package app.aaps.plugins.automation.keys

import app.aaps.core.keys.StringNonPreferenceKey

enum class AutomationStringKey(
    override val key: String,
    override val defaultValue: String,
) : StringNonPreferenceKey {

    AutomationEvents("AUTOMATION_EVENTS", ""),
    AutomationSleepState("AUTOMATION_SLEEP_STATE", ""),
    AutomationLastManualApsModeChange("AUTOMATION_LAST_MANUAL_APS_MODE_CHANGE", ""),
}
