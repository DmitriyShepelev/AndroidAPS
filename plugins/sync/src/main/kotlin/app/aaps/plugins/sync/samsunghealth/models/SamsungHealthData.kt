package app.aaps.plugins.sync.samsunghealth.models

/**
 * Data class representing Samsung Health data to be uploaded to Nightscout
 */

enum class SamsungHealthDataType(val displayName: String) {
    BLOOD_GLUCOSE("Blood Glucose"),
    HEART_RATE("Heart Rate"),
    BLOOD_PRESSURE("Blood Pressure"),
    OXYGEN_SATURATION("Oxygen Saturation"),
    STEPS("Steps"),
    SLEEP("Sleep"),
    BODY_COMPOSITION("Body Composition"),
    EXERCISE("Exercise"),
    WATER_INTAKE("Water Intake"),
    BODY_TEMPERATURE("Body Temperature"),
    SKIN_TEMPERATURE("Skin Temperature"),
    FLOORS_CLIMBED("Floors Climbed"),
    EXERCISE_LOCATION("Exercise Location"),
    USER_PROFILE("User Profile"),
    ENERGY_SCORE("Energy Score")
}

data class SamsungHealthData(
    val dataType: SamsungHealthDataType,
    val timestamp: Long,
    val value: Double,
    val unit: String? = null,
    val extraData: Map<String, Any>? = null,
    val endTime: Long? = null,
    val seriesData: List<SamsungHealthDataPoint>? = null
) {
    /**
     * Unique identifier for this data point, used for server-side deduplication.
     * Combines data type, timestamp, and value hash to ensure uniqueness.
     * Format: DATATYPE_TIMESTAMP_VALUEHASH
     * 
     * This allows Nightscout V3 to deduplicate identical uploads without
     * storing extra state on the client.
     */
    val id: String = run {
        // Include value and endTime in hash for better uniqueness
        val hashContent = buildString {
            append(value.toString())
            endTime?.let { append("_$it") }
            extraData?.entries?.sortedBy { it.key }?.forEach { (k, v) ->
                append("_${k}=${v}")
            }
        }
        val valueHash = hashContent.hashCode().let { 
            // Convert to unsigned hex to avoid negative sign
            String.format("%08x", it)
        }
        "${dataType.name}_${timestamp}_$valueHash"
    }
    
    /**
     * Returns the effective end timestamp for this data point.
     * For data with duration (sleep, exercise), this is the end time.
     * For point-in-time data (heart rate, blood glucose), this equals timestamp.
     */
    fun getEffectiveEndTime(): Long = endTime ?: timestamp
}

data class SamsungHealthDataPoint(
    val timestamp: Long,
    val value: Double,
    val unit: String? = null,
    val extraData: Map<String, Any>? = null
)

data class ExerciseSessionData(
    val startTime: Long,
    val endTime: Long,
    val exerciseType: String,
    val calories: Double? = null,
    val duration: Long? = null,
    val distance: Double? = null,
    val route: List<ExerciseLocationData>? = null,
    // Heart rate summary statistics
    val maxHeartRate: Float? = null,
    val meanHeartRate: Float? = null,
    val minHeartRate: Float? = null,
    // Speed statistics
    val maxSpeed: Float? = null,
    val meanSpeed: Float? = null,
    // Cadence statistics
    val maxCadence: Float? = null,
    val meanCadence: Float? = null,
    // Power statistics
    val maxPower: Float? = null,
    val meanPower: Float? = null,
    // RPM statistics
    val maxRpm: Float? = null,
    val meanRpm: Float? = null,
    // Calorie burn rate statistics
    val maxCalorieBurnRate: Float? = null,
    val meanCalorieBurnRate: Float? = null,
    // Altitude data
    val altitudeGain: Float? = null,
    val altitudeLoss: Float? = null,
    val maxAltitude: Float? = null,
    val minAltitude: Float? = null,
    // Distance on incline/decline
    val inclineDistance: Float? = null,
    val declineDistance: Float? = null,
    // VO2 max
    val vo2Max: Float? = null,
    // Count data (for countable exercises like reps)
    val countType: String? = null,
    val count: Int? = null,
    // Detailed exercise logs (heart rate, cadence, power, speed over time)
    val log: List<ExerciseLogData>? = null,
    // Swimming-specific data
    val swimmingLog: SwimmingLogData? = null,
    // Additional metadata
    val customTitle: String? = null,
    val comment: String? = null
)

data class ExerciseLocationData(
    val latitude: Double,
    val longitude: Double,
    val altitude: Double? = null,
    val accuracy: Float? = null, // Location accuracy
    val timestamp: Long
)

// Swimming-specific data
data class SwimmingLogData(
    val poolLength: Float, // Pool length
    val poolLengthUnit: String, // "meter" or "yard"
    val totalDistance: Float? = null,
    val totalDuration: Long? = null,
    val swimmingIntervals: List<SwimmingIntervalData>? = null
)

data class SwimmingIntervalData(
    val duration: Long,
    val strokeCount: Int,
    val strokeType: String, // e.g., "FREESTYLE", "BACKSTROKE", "BREASTSTROKE", "BUTTERFLY"
    val interval: Int
)

data class ExerciseLogData(
    val timestamp: Long,
    val heartRate: Float? = null,
    val cadence: Float? = null,
    val speed: Float? = null,
    val power: Float? = null,
    val count: Int? = null
)

data class SleepSessionData(
    val startTime: Long,
    val endTime: Long,
    val duration: Long? = null, // Session duration in milliseconds
    val stages: List<SleepStageData> = emptyList()
)

data class SleepStageData(
    val stageType: String,
    val startTime: Long,
    val endTime: Long
)
