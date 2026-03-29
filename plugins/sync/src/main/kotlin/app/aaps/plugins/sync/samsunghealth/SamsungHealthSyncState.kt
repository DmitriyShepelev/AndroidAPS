package app.aaps.plugins.sync.samsunghealth

import app.aaps.core.interfaces.sharedPreferences.SP
import app.aaps.plugins.sync.R
import app.aaps.plugins.sync.samsunghealth.models.SamsungHealthDataType
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Manages persistent sync state for Samsung Health data uploads.
 * 
 * This class stores the timestamp of the last successfully uploaded data point
 * for each data type. This enables cursor-based syncing to:
 * 1. Avoid uploading duplicate data
 * 2. Never miss data even if sync runs are delayed
 * 3. Support full historic backfill on first sync (cursor = 0)
 */
@Singleton
class SamsungHealthSyncState @Inject constructor(
    private val sp: SP
) {
    /**
     * Get the timestamp of the last successfully synced data point for the given data type.
     * Returns 0 if no data has ever been synced (triggers full historic backfill).
     */
    fun getLastSyncTimestamp(dataType: SamsungHealthDataType): Long {
        val key = getKeyForDataType(dataType)
        return sp.getLong(key, 0L)
    }

    /**
     * Update the last sync timestamp after successful upload.
     * Should only be called AFTER confirmed successful upload to Nightscout.
     * 
     * @param dataType The data type that was uploaded
     * @param timestamp The timestamp of the most recent data point in the batch
     */
    fun setLastSyncTimestamp(dataType: SamsungHealthDataType, timestamp: Long) {
        val key = getKeyForDataType(dataType)
        val currentValue = sp.getLong(key, 0L)
        // Only update if the new timestamp is greater (prevents regression)
        if (timestamp > currentValue) {
            sp.putLong(key, timestamp)
        }
    }

    /**
     * Reset sync state for a specific data type, triggering full resync on next run.
     */
    fun resetSyncState(dataType: SamsungHealthDataType) {
        val key = getKeyForDataType(dataType)
        sp.putLong(key, 0L)
    }

    /**
     * Reset all sync state, triggering full resync of all data types.
     */
    fun resetAllSyncState() {
        SamsungHealthDataType.entries.forEach { dataType ->
            resetSyncState(dataType)
        }
    }

    /**
     * Check if this is the first sync for a data type (no prior uploads).
     */
    fun isFirstSync(dataType: SamsungHealthDataType): Boolean {
        return getLastSyncTimestamp(dataType) == 0L
    }

    private fun getKeyForDataType(dataType: SamsungHealthDataType): Int = when (dataType) {
        SamsungHealthDataType.STEPS -> R.string.key_samsung_health_last_sync_steps
        SamsungHealthDataType.HEART_RATE -> R.string.key_samsung_health_last_sync_heart_rate
        SamsungHealthDataType.SLEEP -> R.string.key_samsung_health_last_sync_sleep
        SamsungHealthDataType.EXERCISE -> R.string.key_samsung_health_last_sync_exercise
        SamsungHealthDataType.BLOOD_PRESSURE -> R.string.key_samsung_health_last_sync_blood_pressure
        SamsungHealthDataType.BLOOD_GLUCOSE -> R.string.key_samsung_health_last_sync_blood_glucose
        SamsungHealthDataType.OXYGEN_SATURATION -> R.string.key_samsung_health_last_sync_oxygen_saturation
        SamsungHealthDataType.BODY_COMPOSITION -> R.string.key_samsung_health_last_sync_body_composition
        SamsungHealthDataType.WATER_INTAKE -> R.string.key_samsung_health_last_sync_water
        SamsungHealthDataType.BODY_TEMPERATURE -> R.string.key_samsung_health_last_sync_body_temperature
        SamsungHealthDataType.SKIN_TEMPERATURE -> R.string.key_samsung_health_last_sync_skin_temperature
        SamsungHealthDataType.FLOORS_CLIMBED -> R.string.key_samsung_health_last_sync_floors_climbed
        SamsungHealthDataType.EXERCISE_LOCATION -> R.string.key_samsung_health_last_sync_exercise_location
        SamsungHealthDataType.USER_PROFILE -> R.string.key_samsung_health_last_sync_user_profile
        SamsungHealthDataType.ENERGY_SCORE -> R.string.key_samsung_health_last_sync_energy_score
    }
}
