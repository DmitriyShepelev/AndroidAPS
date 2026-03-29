package app.aaps.plugins.sync.samsunghealth.models

/**
 * Data class representing Samsung Health data to be uploaded to Nightscout
 */

enum class SamsungHealthDataType(
    val displayName: String,
    val description: String,
    val defaultEnabled: Boolean = false
) {
    BLOOD_GLUCOSE("Blood Glucose", "Blood glucose readings (mg/dL)", true),
    HEART_RATE("Heart Rate", "Heart rate measurements (bpm)", true),
    BLOOD_PRESSURE("Blood Pressure", "Blood pressure readings (mmHg)", true),
    OXYGEN_SATURATION("Oxygen Saturation", "Blood oxygen levels (%)", true),
    STEPS("Steps", "Daily step count", true),
    SLEEP("Sleep", "Sleep duration and stages", true),
    BODY_COMPOSITION("Body Composition", "Weight and body fat percentage", true),
    EXERCISE("Exercise", "Exercise sessions with duration and type", false),
    WATER_INTAKE("Water Intake", "Water consumption (ml)", false),
    BODY_TEMPERATURE("Body Temperature", "Body temperature readings (°C)", false),
    SKIN_TEMPERATURE("Skin Temperature", "Skin temperature readings (°C)", false),
    FLOORS_CLIMBED("Floors Climbed", "Floors climbed count", false),
    EXERCISE_LOCATION("Exercise Location", "GPS location data for exercises", false),
    USER_PROFILE("User Profile", "User profile data (height, weight, gender, age)", false),
    ENERGY_SCORE("Energy Score", "Energy score measurement", false);
    
    companion object {
        fun getEnabledByDefault(): List<SamsungHealthDataType> {
            return values().filter { it.defaultEnabled }
        }
    }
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

// Specialized data classes for complex data types

// Blood glucose measurement types
enum class BloodGlucoseMeasurementType {
    WHOLE_BLOOD, PLASMA, SERUM
}

// Blood glucose meal status
enum class BloodGlucoseMealStatus {
    FASTING, BEFORE_MEAL, AFTER_MEAL, GENERAL, UNKNOWN
}

// Blood glucose sample source type
enum class BloodGlucoseSampleSourceType {
    VENOUS, CAPILLARY
}

data class BloodGlucoseData(
    val glucoseLevel: Double, // mmol/L
    val measurementType: BloodGlucoseMeasurementType? = null,
    val mealStatus: BloodGlucoseMealStatus? = null,
    val mealTime: Long? = null, // Timestamp of associated meal
    val insulinInjected: Double? = null, // Insulin amount before measurement
    val medicationTaken: String? = null, // Medication taken before measurement
    val sampleSourceType: BloodGlucoseSampleSourceType? = null,
    val seriesData: List<BloodGlucoseSeriesData>? = null // CGM continuous readings
)

data class BloodGlucoseSeriesData(
    val timestamp: Long,
    val glucoseLevel: Double
)

data class BloodPressureData(
    val systolic: Double,
    val diastolic: Double,
    val mean: Double,
    val pulseRate: Double? = null,
    val medicationTaken: String? = null
)

data class HeartRateData(
    val heartRate: Double, // bpm
    val minHeartRate: Double? = null, // Lowest heart rate
    val maxHeartRate: Double? = null, // Highest heart rate
    val seriesData: List<HeartRateSeriesData>? = null
)

data class HeartRateSeriesData(
    val startTime: Long,
    val endTime: Long,
    val heartRate: Double,
    val min: Double? = null,
    val max: Double? = null
)

data class OxygenSaturationData(
    val oxygenSaturation: Double, // Percentage
    val minOxygenSaturation: Double? = null,
    val maxOxygenSaturation: Double? = null,
    val seriesData: List<OxygenSaturationSeriesData>? = null
)

data class OxygenSaturationSeriesData(
    val startTime: Long,
    val endTime: Long,
    val oxygenSaturation: Double,
    val min: Double? = null,
    val max: Double? = null
)

data class SkinTemperatureData(
    val skinTemperature: Double, // °C
    val minSkinTemperature: Double? = null,
    val maxSkinTemperature: Double? = null,
    val seriesData: List<SkinTemperatureSeriesData>? = null
)

data class SkinTemperatureSeriesData(
    val startTime: Long,
    val endTime: Long,
    val skinTemperature: Double,
    val min: Double? = null,
    val max: Double? = null
)

data class BodyCompositionData(
    val weight: Double, // kg
    val height: Double? = null, // cm
    val bodyFat: Double? = null, // Body fat percentage
    val bodyFatMass: Double? = null, // Body fat mass in kg
    val fatFree: Double? = null, // Fat-free mass percentage
    val fatFreeMass: Double? = null, // Fat-free mass in kg
    val muscleMass: Double? = null, // Muscle mass percentage
    val skeletalMuscle: Double? = null, // Skeletal muscle percentage
    val skeletalMuscleMass: Double? = null, // Skeletal muscle mass in kg
    val totalBodyWater: Double? = null, // Total body water in liters
    val bmi: Double? = null, // Body Mass Index
    val basalMetabolicRate: Double? = null // BMR in kcal/day
)

data class ExerciseData(
    val exerciseType: String,
    val customTitle: String? = null,
    val sessions: List<ExerciseSessionData> = emptyList()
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

data class SleepData(
    val duration: Long, // Total sleep duration in milliseconds
    val sleepScore: Double? = null, // Sleep quality score
    val sessions: List<SleepSessionData> = emptyList(),
    // Associated data during sleep
    val bloodOxygenData: List<OxygenSaturationSeriesData>? = null,
    val skinTemperatureData: List<SkinTemperatureSeriesData>? = null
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

data class UserProfileData(
    val dateOfBirth: String,
    val height: Double,
    val weight: Double,
    val gender: String,
    val nickname: String
)