package app.aaps.plugins.sync.samsunghealth.config

import app.aaps.plugins.sync.samsunghealth.models.SamsungHealthDataType
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Configuration manager for Samsung Health data type preferences
 * Handles user preferences for which data types to sync to Nightscout
 */
@Singleton
class SamsungHealthConfig @Inject constructor() {
    
    private val enabledDataTypes = mutableSetOf<SamsungHealthDataType>()
    
    init {
        // Initialize with default enabled data types
        enabledDataTypes.addAll(SamsungHealthDataType.getEnabledByDefault())
    }
    
    /**
     * Check if a specific data type is enabled for sync
     */
    fun isDataTypeEnabled(dataType: SamsungHealthDataType): Boolean {
        return enabledDataTypes.contains(dataType)
    }
    
    /**
     * Enable a specific data type for sync
     */
    fun enableDataType(dataType: SamsungHealthDataType) {
        enabledDataTypes.add(dataType)
    }
    
    /**
     * Disable a specific data type for sync
     */
    fun disableDataType(dataType: SamsungHealthDataType) {
        enabledDataTypes.remove(dataType)
    }

    /**
     * Enable all data types
     */
    fun enableAllDataTypes() {
        enabledDataTypes.addAll(SamsungHealthDataType.entries.toTypedArray())
    }
    
    /**
     * Disable all data types
     */
    fun disableAllDataTypes() {
        enabledDataTypes.clear()
    }
    
    /**
     * Reset to default configuration
     */
    fun resetToDefaults() {
        enabledDataTypes.clear()
        enabledDataTypes.addAll(SamsungHealthDataType.getEnabledByDefault())
    }
    
    /**
     * Get configuration summary for logging
     */
    fun getConfigurationSummary(): String {
        return "Samsung Health Config - ${enabledDataTypes.size}/${SamsungHealthDataType.values().size} data types enabled"
    }
}
