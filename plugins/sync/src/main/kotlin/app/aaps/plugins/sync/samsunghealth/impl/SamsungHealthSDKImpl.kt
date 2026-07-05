package app.aaps.plugins.sync.samsunghealth.impl

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.plugins.sync.samsunghealth.interfaces.SamsungHealthConnectionCallback
import app.aaps.plugins.sync.samsunghealth.interfaces.SamsungHealthDataCallback
import app.aaps.plugins.sync.samsunghealth.interfaces.SamsungHealthDataReadCallback
import app.aaps.plugins.sync.samsunghealth.interfaces.SamsungHealthPermissionCallback
import app.aaps.plugins.sync.samsunghealth.interfaces.SamsungHealthSDKInterface
import app.aaps.plugins.sync.samsunghealth.models.SamsungHealthData
import app.aaps.plugins.sync.samsunghealth.models.SamsungHealthDataPoint
import app.aaps.plugins.sync.samsunghealth.models.SamsungHealthDataType
import app.aaps.plugins.sync.samsunghealth.models.ExerciseSessionData
import app.aaps.plugins.sync.samsunghealth.models.ExerciseLocationData
import app.aaps.plugins.sync.samsunghealth.models.SleepSessionData
import app.aaps.plugins.sync.samsunghealth.models.SleepStageData
import com.samsung.android.sdk.health.data.HealthDataService
import com.samsung.android.sdk.health.data.HealthDataStore
import com.samsung.android.sdk.health.data.data.HealthDataPoint as ShHealthDataPoint
import com.samsung.android.sdk.health.data.data.entries.ExerciseSession
import com.samsung.android.sdk.health.data.data.entries.SleepSession
import com.samsung.android.sdk.health.data.permission.AccessType
import com.samsung.android.sdk.health.data.permission.Permission
import com.samsung.android.sdk.health.data.request.DataType
import com.samsung.android.sdk.health.data.request.DataTypes
import com.samsung.android.sdk.health.data.request.LocalTimeFilter
import com.samsung.android.sdk.health.data.request.ReadDataRequest
import com.samsung.android.sdk.health.data.response.DataResponse
// Extension functions provided by helper; import the methods, not the object
import com.samsung.android.sdk.health.data.helper.aggregate
import com.samsung.android.sdk.health.data.helper.read
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SamsungHealthSDKImpl @Inject constructor(
    private val aapsLogger: AAPSLogger
) : SamsungHealthSDKInterface {

    private val handler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private var appContext: Context? = null
    private var store: HealthDataStore? = null
    private var connected: Boolean = false

    override fun initialize(context: Context, callback: SamsungHealthConnectionCallback) {
        scope.launch {
            try {
                appContext = context.applicationContext
                store = HealthDataService.getStore(context)
                connected = true
                withContext(Dispatchers.Main) { callback.onConnected() }
        } catch (e: Exception) {
                aapsLogger.error(LTag.NSCLIENT, "Samsung Health init error", e)
                connected = false
                withContext(Dispatchers.Main) { callback.onConnectionFailed("Init failed: ${e.message}") }
            }
        }
    }

    override fun isSamsungHealthAvailable(): Boolean = true

    override fun startObserving(
        dataTypes: List<SamsungHealthDataType>,
        callback: SamsungHealthDataCallback
    ) {
        // Optional: could implement differential change reads. Keep no-op for now.
        aapsLogger.info(LTag.NSCLIENT, "startObserving called for ${dataTypes.map { it.name }}")
    }

    override fun stopObserving() {
        // No long-running observers started.
    }

    override fun requestPermissions(
        dataTypes: List<SamsungHealthDataType>,
        activity: Activity?,
        callback: SamsungHealthPermissionCallback
    ) {
        val currentStore = store
        val ctx = appContext
        if (currentStore == null || ctx == null) {
            callback.onPermissionsDenied(dataTypes)
            return
        }

        scope.launch {
            try {
                val permissions = dataTypes
                    .mapNotNull { mapToSamsungDataType(it) }
                    .map { Permission.of(it, AccessType.READ) }
                    .toSet()
                
                // First check which permissions are already granted
                val alreadyGranted = currentStore.getGrantedPermissions(permissions)
                
                if (alreadyGranted.containsAll(permissions)) {
                    // All permissions already granted
                    aapsLogger.info(LTag.NSCLIENT, "All Samsung Health permissions already granted")
                    withContext(Dispatchers.Main) { callback.onPermissionsGranted(dataTypes) }
                } else {
                    // Need to request missing permissions
                    val missingPermissions = permissions.toMutableSet().apply { removeAll(alreadyGranted) }
                    aapsLogger.info(LTag.NSCLIENT, "Requesting ${missingPermissions.size} missing Samsung Health permissions")
                    
                    if (activity != null) {
                        // Request permissions - this will show the Samsung Health permission dialog
                        val newlyGranted = currentStore.requestPermissions(missingPermissions, activity)
                        val allGranted = alreadyGranted + newlyGranted
                        
                        if (allGranted.containsAll(permissions)) {
                            aapsLogger.info(LTag.NSCLIENT, "Samsung Health permissions granted after request")
                            withContext(Dispatchers.Main) { callback.onPermissionsGranted(dataTypes) }
                        } else {
                            aapsLogger.warn(LTag.NSCLIENT, "Some Samsung Health permissions were denied")
                            withContext(Dispatchers.Main) { callback.onPermissionsDenied(dataTypes) }
                        }
                    } else {
                        // No activity provided, cannot show permission dialog
                        aapsLogger.warn(LTag.NSCLIENT, "Cannot request permissions: no Activity provided. Please open Samsung Health settings.")
                        withContext(Dispatchers.Main) { callback.onPermissionsDenied(dataTypes) }
                    }
                }
            } catch (e: Exception) {
                aapsLogger.error(LTag.NSCLIENT, "Permission request failed", e)
                withContext(Dispatchers.Main) { callback.onPermissionsDenied(dataTypes) }
            }
        }
    }

    override fun readData(
        dataType: SamsungHealthDataType,
        callback: SamsungHealthDataReadCallback
    ) {
        val end = LocalDateTime.now()
        val start = end.minusMinutes(5)
        readDataWithTimeRange(dataType, start, end, callback)
    }

    override fun readDataWithTimeRange(
        dataType: SamsungHealthDataType,
        startTime: LocalDateTime,
        endTime: LocalDateTime,
        callback: SamsungHealthDataReadCallback
    ) {
        val currentStore = store
        if (currentStore == null) {
            callback.onReadFailed(dataType, "Store not initialized")
            return
        }
        
        scope.launch {
            try {
                val result = when (dataType) {
                    SamsungHealthDataType.STEPS -> readSteps(currentStore, startTime, endTime)
                    SamsungHealthDataType.HEART_RATE -> readGeneric(currentStore, DataTypes.HEART_RATE, startTime, endTime)
                    SamsungHealthDataType.BLOOD_PRESSURE -> readGeneric(currentStore, DataTypes.BLOOD_PRESSURE, startTime, endTime)
                    SamsungHealthDataType.BLOOD_GLUCOSE -> readGeneric(currentStore, DataTypes.BLOOD_GLUCOSE, startTime, endTime)
                    SamsungHealthDataType.OXYGEN_SATURATION -> readGeneric(currentStore, DataTypes.BLOOD_OXYGEN, startTime, endTime)
                    SamsungHealthDataType.SLEEP -> readGeneric(currentStore, DataTypes.SLEEP, startTime, endTime)
                    SamsungHealthDataType.BODY_COMPOSITION -> readGeneric(currentStore, DataTypes.BODY_COMPOSITION, startTime, endTime)
                    SamsungHealthDataType.EXERCISE -> readAggregateExercise(currentStore, startTime, endTime)
                    SamsungHealthDataType.WATER_INTAKE -> readGeneric(currentStore, DataTypes.WATER_INTAKE, startTime, endTime)
                    SamsungHealthDataType.BODY_TEMPERATURE -> readGeneric(currentStore, DataTypes.BODY_TEMPERATURE, startTime, endTime)
                    SamsungHealthDataType.SKIN_TEMPERATURE -> readGeneric(currentStore, DataTypes.SKIN_TEMPERATURE, startTime, endTime)
                    SamsungHealthDataType.FLOORS_CLIMBED -> readGeneric(currentStore, DataTypes.FLOORS_CLIMBED, startTime, endTime)
                    SamsungHealthDataType.EXERCISE_LOCATION -> readExerciseLocation(currentStore, startTime, endTime)
                    SamsungHealthDataType.USER_PROFILE -> readUserProfile(currentStore)
                    SamsungHealthDataType.ENERGY_SCORE -> readGeneric(currentStore, DataTypes.ENERGY_SCORE, startTime, endTime)
                }
                withContext(Dispatchers.Main) { callback.onDataRead(dataType, result) }
            } catch (e: Exception) {
                aapsLogger.error(LTag.NSCLIENT, "Read failed", e)
                withContext(Dispatchers.Main) { callback.onReadFailed(dataType, e.message ?: "Unknown error") }
            }
        }
    }

    override fun readAggregatedData(
        dataType: SamsungHealthDataType,
        startTime: LocalDateTime,
        endTime: LocalDateTime,
        callback: SamsungHealthDataReadCallback
    ) {
        val currentStore = store
        if (currentStore == null) {
            callback.onReadFailed(dataType, "Store not initialized")
            return
        }
        
        scope.launch {
            try {
                val results = when (dataType) {
                    SamsungHealthDataType.STEPS -> readSteps(currentStore, startTime, endTime)
                    SamsungHealthDataType.EXERCISE -> readAggregateExercise(currentStore, startTime, endTime)
                    SamsungHealthDataType.WATER_INTAKE -> readAggregateWater(currentStore, startTime, endTime)
                    else -> emptyList()
                }
                withContext(Dispatchers.Main) { callback.onDataRead(dataType, results) }
            } catch (e: Exception) {
                aapsLogger.error(LTag.NSCLIENT, "Aggregate read failed", e)
                withContext(Dispatchers.Main) { callback.onReadFailed(dataType, e.message ?: "Unknown error") }
            }
        }
    }

    override fun readChangedData(
        dataType: SamsungHealthDataType,
        sinceTimestamp: Long,
        callback: SamsungHealthDataReadCallback
    ) {
        // Basic implementation: perform a normal range read from 'since' to now.
        val start = LocalDateTime.ofEpochSecond(sinceTimestamp / 1000, 0, ZoneOffset.UTC)
        val end = LocalDateTime.now()
        readDataWithTimeRange(dataType, start, end, callback)
    }

    // Internal helpers

    private suspend fun <S : ReadDataRequest.Builder<ShHealthDataPoint>> readGeneric(
        store: HealthDataStore,
        type: com.samsung.android.sdk.health.data.request.DataType.Readable<ShHealthDataPoint, S>,
        start: LocalDateTime,
        end: LocalDateTime
    ): List<SamsungHealthData> {
        val response: DataResponse<ShHealthDataPoint> = store.read(type) {
            // Most data types use DualTimeBuilder; try to apply a local time filter if available
            val dualTimeBuilder = this as? ReadDataRequest.DualTimeBuilder<*>
            if (dualTimeBuilder != null) {
                @Suppress("UNCHECKED_CAST")
                (dualTimeBuilder as ReadDataRequest.DualTimeBuilder<ShHealthDataPoint>)
                    .setLocalTimeFilter(LocalTimeFilter.of(start, end))
            } else {
                aapsLogger.warn(LTag.NSCLIENT, "Cannot apply local time filter for {}: builder {}", type::class.java.name, this::class.java.name)
            }
            this
        }
        return response.dataList.mapNotNull { mapPoint(type, it) }
    }

    private suspend fun readUserProfile(store: HealthDataStore): List<SamsungHealthData> {
        val request = DataTypes.USER_PROFILE.readDataRequestBuilder.build()
        val response = store.readData(request)
        val now = System.currentTimeMillis()
        return response.dataList.map { dp ->
            val extras = mutableMapOf<String, Any>()
            putIfNotNull(extras, "dateOfBirth", dp.getValue(DataType.UserProfileDataType.DATE_OF_BIRTH))
            putIfNotNull(extras, "height", dp.getValue(DataType.UserProfileDataType.HEIGHT))
            putIfNotNull(extras, "weight", dp.getValue(DataType.UserProfileDataType.WEIGHT))
            putIfNotNull(extras, "gender", dp.getValue(DataType.UserProfileDataType.GENDER)?.toString())
            putIfNotNull(extras, "nickname", dp.getValue(DataType.UserProfileDataType.NICKNAME))
            SamsungHealthData(
                dataType = SamsungHealthDataType.USER_PROFILE,
                timestamp = now,
                value = 0.0,
                unit = null,
                extraData = extras
            )
        }
    }

    @Suppress("UNUSED_PARAMETER")
    private suspend fun readExerciseLocation(
        store: HealthDataStore,
        start: LocalDateTime,
        end: LocalDateTime
    ): List<SamsungHealthData> {
        // Exercise location data is associated with exercise sessions and should be
        // retrieved as part of exercise data. The Samsung Health SDK doesn't expose
        // EXERCISE_LOCATION as a standalone readable data type.
        // Location data can be accessed through ExerciseSession route property when available.
        return emptyList()
    }

    private suspend fun readSteps(
        store: HealthDataStore,
        start: LocalDateTime,
        end: LocalDateTime
    ): List<SamsungHealthData> {
        val response = store.aggregate(DataType.StepsType.TOTAL) {
            val local = this as? com.samsung.android.sdk.health.data.request.AggregateRequest.LocalTimeBuilder<Long>
            if (local != null) {
                local.setLocalTimeFilter(LocalTimeFilter.of(start, end))
            } else {
                aapsLogger.warn(LTag.NSCLIENT, "Cannot apply local time filter for STEPS: builder {}", this::class.java.name)
            }
            this
        }
        return response.dataList.map { agg ->
            SamsungHealthData(
                dataType = SamsungHealthDataType.STEPS,
                timestamp = toEpochMillis(agg.getStartLocalDateTime()),
                value = (agg.value ?: 0L).toDouble(),
                unit = "steps",
                endTime = toEpochMillis(agg.getEndLocalDateTime())
            )
        }
    }

    private suspend fun readAggregateExercise(
        store: HealthDataStore,
        start: LocalDateTime,
        end: LocalDateTime
    ): List<SamsungHealthData> {
        // Read detailed exercise data with sessions instead of just aggregating duration
        // Per Samsung Health SDK docs, ExerciseType contains SESSIONS (list of ExerciseSession)
        // Each ExerciseSession has: exerciseType, duration, calories, distance, route, customTitle, etc.
        val response: DataResponse<ShHealthDataPoint> = store.read(DataTypes.EXERCISE) {
            val dual = this as? ReadDataRequest.DualTimeBuilder<ShHealthDataPoint>
            if (dual != null) {
                dual.setLocalTimeFilter(LocalTimeFilter.of(start, end))
            } else {
                aapsLogger.warn(LTag.NSCLIENT, "Cannot apply local time filter for EXERCISE: builder {}", this::class.java.name)
            }
            this
        }
        
        return response.dataList.mapNotNull { exercisePoint ->
            try {
                val startMs = toEpochMillis(exercisePoint.getStartLocalDateTime())
                val endMs = exercisePoint.getEndLocalDateTime()?.let { toEpochMillis(it) }
                
                // Get the main exercise type for this record
                val exerciseType = exercisePoint.getValue(DataType.ExerciseType.EXERCISE_TYPE)
                    ?.toString() ?: "UNKNOWN"
                val customTitle = exercisePoint.getValue(DataType.ExerciseType.CUSTOM_TITLE)?.toString()
                
                // Get the list of exercise sessions using Companion.SESSIONS as per SDK docs
                val sessionsList = exercisePoint.getValue(DataType.ExerciseType.Companion.SESSIONS)
                val sessions = mutableListOf<ExerciseSessionData>()
                
                // Calculate totals from sessions
                var totalCalories = 0.0
                var totalDurationMs = 0L
                var totalDistanceMeters = 0.0
                
                @Suppress("UNCHECKED_CAST")
                (sessionsList as? List<ExerciseSession>)?.forEach { session ->
                    val sessionStartMs = session.startTime.toEpochMilli()
                    val sessionEndMs = session.endTime.toEpochMilli()
                    val sessionType = session.exerciseType.name
                    val sessionCalories = session.calories.toDouble()
                    val sessionDurationMs = session.duration.toMillis()
                    val sessionDistanceMeters = session.distance?.toDouble()
                    val sessionCustomTitle = session.customTitle
                    
                    totalCalories += sessionCalories
                    totalDurationMs += sessionDurationMs
                    sessionDistanceMeters?.let { totalDistanceMeters += it }
                    
                    // Convert route data if available
                    val routeData = session.route?.map { loc ->
                        ExerciseLocationData(
                            latitude = loc.latitude.toDouble(),
                            longitude = loc.longitude.toDouble(),
                            altitude = loc.altitude?.toDouble(),
                            timestamp = loc.timestamp.toEpochMilli()
                        )
                    }
                    
                    sessions.add(ExerciseSessionData(
                        startTime = sessionStartMs,
                        endTime = sessionEndMs,
                        exerciseType = sessionType,
                        calories = sessionCalories,
                        duration = sessionDurationMs,
                        distance = sessionDistanceMeters,
                        route = routeData
                    ))
                }
                
                // Build extraData with exercise-specific fields expected by the schema
                val extraData = mutableMapOf<String, Any>(
                    "exerciseType" to exerciseType,
                    "duration" to totalDurationMs,  // Duration in milliseconds
                    "calories" to totalCalories
                )
                if (totalDistanceMeters > 0) {
                    extraData["distance"] = totalDistanceMeters  // Distance in meters
                }
                customTitle?.let { extraData["customTitle"] = it }
                if (sessions.isNotEmpty()) {
                    extraData["sessions"] = sessions
                }
                
                SamsungHealthData(
                    dataType = SamsungHealthDataType.EXERCISE,
                    timestamp = startMs,
                    value = totalCalories,  // Primary value is calories burned
                    unit = "kcal",
                    endTime = endMs,
                    extraData = extraData
                )
            } catch (e: Exception) {
                aapsLogger.error(LTag.NSCLIENT, "Error parsing exercise data point", e)
                null
            }
        }
    }

    private suspend fun readAggregateWater(
        store: HealthDataStore,
        start: LocalDateTime,
        end: LocalDateTime
    ): List<SamsungHealthData> {
        val response = store.aggregate(DataType.WaterIntakeType.TOTAL) {
            val local = this as? com.samsung.android.sdk.health.data.request.AggregateRequest.LocalTimeBuilder<Long>
            if (local != null) {
                local.setLocalTimeFilter(LocalTimeFilter.of(start, end))
            } else {
                aapsLogger.warn(LTag.NSCLIENT, "Cannot apply local time filter for WATER_INTAKE: builder {}", this::class.java.name)
            }
            this
        }
        return response.dataList.map { agg ->
            SamsungHealthData(
                dataType = SamsungHealthDataType.WATER_INTAKE,
                timestamp = toEpochMillis(agg.getStartLocalDateTime()),
                value = anyToDouble(agg.value),
                unit = "ml",
                endTime = toEpochMillis(agg.getEndLocalDateTime())
            )
        }
    }

    private fun mapPoint(
        type: com.samsung.android.sdk.health.data.request.DataType.Readable<ShHealthDataPoint, out ReadDataRequest.Builder<ShHealthDataPoint>>,
        p: ShHealthDataPoint
    ): SamsungHealthData? {
        val startMs = toEpochMillis(p.getStartLocalDateTime())
        val endMs = p.getEndLocalDateTime()?.let { toEpochMillis(it) }

        return when (type) {
            DataTypes.HEART_RATE -> {
                val hrVal = anyToDouble(p.getValue(DataType.HeartRateType.HEART_RATE))
                val minHr = p.getValue(DataType.HeartRateType.MIN_HEART_RATE)?.let { anyToDouble(it) }
                val maxHr = p.getValue(DataType.HeartRateType.MAX_HEART_RATE)?.let { anyToDouble(it) }
                val extraData = mutableMapOf<String, Any>()
                minHr?.let { extraData["minHeartRate"] = it }
                maxHr?.let { extraData["maxHeartRate"] = it }
                SamsungHealthData(
                    SamsungHealthDataType.HEART_RATE,
                    startMs,
                    hrVal,
                    "bpm",
                    extraData = if (extraData.isNotEmpty()) extraData else null,
                    endTime = endMs
                )
            }
            DataTypes.BLOOD_PRESSURE -> {
                val systolic = anyToDouble(p.getValue(DataType.BloodPressureType.SYSTOLIC))
                val diastolic = anyToDouble(p.getValue(DataType.BloodPressureType.DIASTOLIC))
                val mean = anyToDouble(p.getValue(DataType.BloodPressureType.MEAN))
                val pulseRate = p.getValue(DataType.BloodPressureType.PULSE_RATE)?.let { anyToDouble(it) }
                val extraData = mutableMapOf<String, Any>(
                    "systolic" to systolic,
                    "diastolic" to diastolic,
                    "mean" to mean
                )
                pulseRate?.let { extraData["pulseRate"] = it }
                SamsungHealthData(
                    SamsungHealthDataType.BLOOD_PRESSURE,
                    startMs,
                    systolic,
                    "mmHg",
                    extraData = extraData,
                    endTime = endMs
                )
            }
            DataTypes.BLOOD_GLUCOSE -> {
                val glucose = anyToDouble(p.getValue(DataType.BloodGlucoseType.GLUCOSE_LEVEL))
                val measurementType = p.getValue(DataType.BloodGlucoseType.MEASUREMENT_TYPE)?.toString()
                val mealStatus = p.getValue(DataType.BloodGlucoseType.MEAL_STATUS)?.toString()
                val mealTime = p.getValue(DataType.BloodGlucoseType.MEAL_TIME)?.let { (it as? java.time.Instant)?.toEpochMilli() }
                val insulinInjected = p.getValue(DataType.BloodGlucoseType.INSULIN_INJECTED)?.let { anyToDouble(it) }
                val medicationTaken = p.getValue(DataType.BloodGlucoseType.MEDICATION_TAKEN)?.toString()
                val sampleSourceType = p.getValue(DataType.BloodGlucoseType.SAMPLE_SOURCE_TYPE)?.toString()
                val extraData = mutableMapOf<String, Any>()
                measurementType?.let { extraData["measurementType"] = it }
                mealStatus?.let { extraData["mealStatus"] = it }
                mealTime?.let { extraData["mealTime"] = it }
                insulinInjected?.let { extraData["insulinInjected"] = it }
                medicationTaken?.let { extraData["medicationTaken"] = it }
                sampleSourceType?.let { extraData["sampleSourceType"] = it }
                SamsungHealthData(
                    SamsungHealthDataType.BLOOD_GLUCOSE,
                    startMs,
                    glucose,
                    "mmol/L",
                    extraData = if (extraData.isNotEmpty()) extraData else null,
                    endTime = endMs
                )
            }
            DataTypes.BLOOD_OXYGEN -> {
                val spo2 = anyToDouble(p.getValue(DataType.BloodOxygenType.OXYGEN_SATURATION))
                val minSpo2 = p.getValue(DataType.BloodOxygenType.MIN_OXYGEN_SATURATION)?.let { anyToDouble(it) }
                val maxSpo2 = p.getValue(DataType.BloodOxygenType.MAX_OXYGEN_SATURATION)?.let { anyToDouble(it) }
                val extraData = mutableMapOf<String, Any>()
                minSpo2?.let { extraData["minOxygenSaturation"] = it }
                maxSpo2?.let { extraData["maxOxygenSaturation"] = it }
                SamsungHealthData(
                    SamsungHealthDataType.OXYGEN_SATURATION,
                    startMs,
                    spo2,
                    "%",
                    extraData = if (extraData.isNotEmpty()) extraData else null,
                    endTime = endMs
                )
            }
            DataTypes.SLEEP -> {
                val durationMin = anyToDouble(p.getValue(DataType.SleepType.DURATION))
                val sleepScore = p.getValue(DataType.SleepType.SLEEP_SCORE)?.let { anyToDouble(it) }
                
                // Get sleep sessions with stages per Samsung Health SDK docs
                // SESSIONS field contains List<SleepSession> per SDK documentation
                val sessionsList = p.getValue(DataType.SleepType.SESSIONS)
                val sessions = mutableListOf<SleepSessionData>()
                
                aapsLogger.info(LTag.NSCLIENT, "SLEEP_DEBUG: Reading sleep data point uid=${p.uid}")
                aapsLogger.info(LTag.NSCLIENT, "SLEEP_DEBUG: duration=$durationMin min, sleepScore=$sleepScore")
                aapsLogger.info(LTag.NSCLIENT, "SLEEP_DEBUG: sessionsList type=${sessionsList?.javaClass?.name}, isNull=${sessionsList == null}")
                
                if (sessionsList != null) {
                    aapsLogger.info(LTag.NSCLIENT, "SLEEP_DEBUG: sessionsList raw content: $sessionsList")
                    
                    @Suppress("UNCHECKED_CAST")
                    val typedSessionsList = sessionsList as List<SleepSession>
                    
                    if (typedSessionsList.isEmpty()) {
                        aapsLogger.info(LTag.NSCLIENT, "SLEEP_DEBUG: Sessions list is empty")
                    } else {
                        aapsLogger.info(LTag.NSCLIENT, "SLEEP_DEBUG: Successfully cast to List<SleepSession>, count=${typedSessionsList.size}")
                        
                        typedSessionsList.forEach { session ->
                            aapsLogger.info(LTag.NSCLIENT, "SLEEP_DEBUG: Session: start=${session.startTime}, end=${session.endTime}, duration=${session.duration}")
                            aapsLogger.info(LTag.NSCLIENT, "SLEEP_DEBUG: Session stages property isNull=${session.stages == null}, count=${session.stages?.size ?: 0}")
                            
                            val stages = session.stages?.mapNotNull { sleepStage ->
                                try {
                                    aapsLogger.debug(LTag.NSCLIENT, "SLEEP_DEBUG: Stage: type=${sleepStage.stage.name}, start=${sleepStage.startTime}, end=${sleepStage.endTime}")
                                    SleepStageData(
                                        stageType = sleepStage.stage.name,
                                        startTime = sleepStage.startTime.toEpochMilli(),
                                        endTime = sleepStage.endTime.toEpochMilli()
                                    )
                                } catch (e: Exception) {
                                    aapsLogger.error(LTag.NSCLIENT, "SLEEP_DEBUG: Error processing sleep stage", e)
                                    null
                                }
                            } ?: emptyList()
                            
                            sessions.add(SleepSessionData(
                                startTime = session.startTime.toEpochMilli(),
                                endTime = session.endTime.toEpochMilli(),
                                stages = stages
                            ))
                            
                            aapsLogger.info(LTag.NSCLIENT, "SLEEP_DEBUG: Added session with ${stages.size} stages")
                        }
                    }
                } else {
                    aapsLogger.warn(LTag.NSCLIENT, "SLEEP_DEBUG: SESSIONS field returned null - device may not support sleep stages")
                }
                
                val extraData = mutableMapOf<String, Any>()
                extraData["sleepDuration"] = durationMin  // Duration in minutes
                sleepScore?.let { extraData["sleepScore"] = it }
                if (sessions.isNotEmpty()) {
                    val totalStages = sessions.sumOf { it.stages.size }
                    extraData["sessions"] = sessions
                    aapsLogger.info(LTag.NSCLIENT, "SLEEP_DEBUG: Final result - ${sessions.size} sessions with $totalStages total stages")
                } else {
                    aapsLogger.warn(LTag.NSCLIENT, "SLEEP_DEBUG: No sessions extracted from sleep data")
                }
                
                SamsungHealthData(
                    SamsungHealthDataType.SLEEP,
                    startMs,
                    durationMin,
                    "min",
                    extraData = if (extraData.isNotEmpty()) extraData else null,
                    endTime = endMs
                )
            }
            DataTypes.BODY_COMPOSITION -> {
                val weightKg = anyToDouble(p.getValue(DataType.BodyCompositionType.WEIGHT))
                val heightCm = anyToDouble(p.getValue(DataType.BodyCompositionType.HEIGHT))
                val bodyFat = anyToDouble(p.getValue(DataType.BodyCompositionType.BODY_FAT))
                val bmi = anyToDouble(p.getValue(DataType.BodyCompositionType.BODY_MASS_INDEX))
                val extraData = mutableMapOf<String, Any>(
                    "weight" to weightKg,
                    "height" to heightCm,
                    "bodyFat" to bodyFat,
                    "bmi" to bmi
                )
                // Add additional body composition fields per SDK docs
                putIfNotNull(extraData, "bodyFatMass", p.getValue(DataType.BodyCompositionType.BODY_FAT_MASS)?.let { anyToDouble(it) })
                putIfNotNull(extraData, "fatFree", p.getValue(DataType.BodyCompositionType.FAT_FREE)?.let { anyToDouble(it) })
                putIfNotNull(extraData, "fatFreeMass", p.getValue(DataType.BodyCompositionType.FAT_FREE_MASS)?.let { anyToDouble(it) })
                putIfNotNull(extraData, "muscleMass", p.getValue(DataType.BodyCompositionType.MUSCLE_MASS)?.let { anyToDouble(it) })
                putIfNotNull(extraData, "skeletalMuscle", p.getValue(DataType.BodyCompositionType.SKELETAL_MUSCLE)?.let { anyToDouble(it) })
                putIfNotNull(extraData, "skeletalMuscleMass", p.getValue(DataType.BodyCompositionType.SKELETAL_MUSCLE_MASS)?.let { anyToDouble(it) })
                putIfNotNull(extraData, "totalBodyWater", p.getValue(DataType.BodyCompositionType.TOTAL_BODY_WATER)?.let { anyToDouble(it) })
                putIfNotNull(extraData, "basalMetabolicRate", p.getValue(DataType.BodyCompositionType.BASAL_METABOLIC_RATE)?.let { anyToDouble(it) })
                SamsungHealthData(
                    SamsungHealthDataType.BODY_COMPOSITION,
                    startMs,
                    weightKg,
                    "kg",
                    extraData = extraData,
                    endTime = endMs
                )
            }
            DataTypes.EXERCISE -> null
            DataTypes.WATER_INTAKE -> {
                val amount = anyToDouble(p.getValue(DataType.WaterIntakeType.AMOUNT))
                SamsungHealthData(SamsungHealthDataType.WATER_INTAKE, startMs, amount, "ml", endTime = endMs)
            }
            DataTypes.BODY_TEMPERATURE -> {
                val temp = anyToDouble(p.getValue(DataType.BodyTemperatureType.BODY_TEMPERATURE))
                SamsungHealthData(SamsungHealthDataType.BODY_TEMPERATURE, startMs, temp, "°C", endTime = endMs)
            }
            DataTypes.SKIN_TEMPERATURE -> {
                val temp = anyToDouble(p.getValue(DataType.SkinTemperatureType.SKIN_TEMPERATURE))
                val minTemp = p.getValue(DataType.SkinTemperatureType.MIN_SKIN_TEMPERATURE)?.let { anyToDouble(it) }
                val maxTemp = p.getValue(DataType.SkinTemperatureType.MAX_SKIN_TEMPERATURE)?.let { anyToDouble(it) }
                val extraData = mutableMapOf<String, Any>()
                minTemp?.let { extraData["minSkinTemperature"] = it }
                maxTemp?.let { extraData["maxSkinTemperature"] = it }
                SamsungHealthData(
                    SamsungHealthDataType.SKIN_TEMPERATURE,
                    startMs,
                    temp,
                    "°C",
                    extraData = if (extraData.isNotEmpty()) extraData else null,
                    endTime = endMs
                )
            }
            DataTypes.FLOORS_CLIMBED -> {
                val floors = anyToDouble(p.getValue(DataType.FloorsClimbedType.FLOOR))
                SamsungHealthData(SamsungHealthDataType.FLOORS_CLIMBED, startMs, floors, "floors", endTime = endMs)
            }
            DataTypes.ENERGY_SCORE -> {
                val score = anyToDouble(p.getValue(DataType.EnergyScoreType.ENERGY_SCORE))
                SamsungHealthData(SamsungHealthDataType.ENERGY_SCORE, startMs, score, "score", endTime = endMs)
            }
            DataTypes.EXERCISE_LOCATION -> null // Route data is associated with ExerciseSession; handled via EXERCISE
            else -> null
        }
    }

    private fun mapToSamsungDataType(type: SamsungHealthDataType): com.samsung.android.sdk.health.data.request.DataType? = when (type) {
        SamsungHealthDataType.STEPS -> DataTypes.STEPS
        SamsungHealthDataType.HEART_RATE -> DataTypes.HEART_RATE
        SamsungHealthDataType.BLOOD_PRESSURE -> DataTypes.BLOOD_PRESSURE
        SamsungHealthDataType.BLOOD_GLUCOSE -> DataTypes.BLOOD_GLUCOSE
        SamsungHealthDataType.OXYGEN_SATURATION -> DataTypes.BLOOD_OXYGEN
        SamsungHealthDataType.SLEEP -> DataTypes.SLEEP
        SamsungHealthDataType.BODY_COMPOSITION -> DataTypes.BODY_COMPOSITION
        SamsungHealthDataType.EXERCISE -> DataTypes.EXERCISE
        SamsungHealthDataType.WATER_INTAKE -> DataTypes.WATER_INTAKE
        SamsungHealthDataType.BODY_TEMPERATURE -> DataTypes.BODY_TEMPERATURE
        SamsungHealthDataType.SKIN_TEMPERATURE -> DataTypes.SKIN_TEMPERATURE
        SamsungHealthDataType.FLOORS_CLIMBED -> DataTypes.FLOORS_CLIMBED
        SamsungHealthDataType.EXERCISE_LOCATION -> DataTypes.EXERCISE_LOCATION
        SamsungHealthDataType.USER_PROFILE -> DataTypes.USER_PROFILE
        SamsungHealthDataType.ENERGY_SCORE -> DataTypes.ENERGY_SCORE
    }

    private fun anyToDouble(v: Any?): Double {
        return when (v) {
            is Int -> v.toDouble()
            is Long -> v.toDouble()
            is Float -> v.toDouble()
            is Double -> v
            is String -> v.toDoubleOrNull() ?: 0.0
            else -> 0.0
        }
    }

    private fun toEpochMillis(dt: LocalDateTime): Long {
        val zone: ZoneId = ZoneId.systemDefault()
        return dt.atZone(zone).toInstant().toEpochMilli()
    }

    private fun putIfNotNull(map: MutableMap<String, Any>, key: String, value: Any?) {
        if (value != null) map[key] = value
    }
}