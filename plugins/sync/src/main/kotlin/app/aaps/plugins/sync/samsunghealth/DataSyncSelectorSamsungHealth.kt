package app.aaps.plugins.sync.samsunghealth

import android.content.Context
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkManager
import app.aaps.core.data.model.DS
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.sync.DataSyncSelector
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.IntKey
import app.aaps.core.keys.Preferences
import app.aaps.plugins.sync.samsunghealth.events.EventSamsungHealthNewLog
import app.aaps.plugins.sync.samsunghealth.events.EventSamsungHealthStatus
import app.aaps.plugins.sync.samsunghealth.models.SamsungHealthData
import app.aaps.plugins.sync.samsunghealth.models.SamsungHealthDataType
import app.aaps.plugins.sync.samsunghealth.models.SleepSessionData
import app.aaps.plugins.sync.samsunghealth.models.ExerciseSessionData
import app.aaps.plugins.sync.samsunghealth.models.ExerciseLocationData
import app.aaps.plugins.sync.samsunghealth.workers.SamsungHealthDataSyncWorker
import app.aaps.plugins.sync.samsunghealth.interfaces.SamsungHealthSDKInterface
import app.aaps.plugins.sync.samsunghealth.interfaces.SamsungHealthPermissionCallback
import app.aaps.plugins.sync.samsunghealth.interfaces.SamsungHealthDataReadCallback
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

/**
 * Samsung Health data sync selector with cursor-based incremental sync.
 * 
 * Architecture:
 * 1. Stores last successful sync timestamp per data type
 * 2. On each sync run, reads data from last cursor to now
 * 3. Updates cursor ONLY after successful upload confirmation
 * 4. First sync (cursor=0) fetches all available historic data
 * 5. Uses unique IDs per data point for server-side deduplication as backup
 */
@Singleton
class DataSyncSelectorSamsungHealth @Inject constructor(
    private val context: Context,
    private val aapsLogger: AAPSLogger,
    private val rxBus: RxBus,
    private val preferences: Preferences,
    private val dateUtil: DateUtil,
    private val activePlugin: ActivePlugin,
    private val samsungHealthSDK: SamsungHealthSDKInterface,
    private val syncState: SamsungHealthSyncState
) : DataSyncSelector {

    private val sync = Any()
    private var running = false
    
    // Track pending uploads per data type for cursor management
    private val pendingUploads = ConcurrentHashMap<SamsungHealthDataType, MutableList<SamsungHealthData>>()
    private val uploadSuccessCount = AtomicInteger(0)
    private val uploadFailureCount = AtomicInteger(0)

    // Maximum historic data fetch on first sync (30 days)
    companion object {
        private const val MAX_HISTORIC_DAYS = 30L
        private const val PERMISSION_TIMEOUT_MS = 5000L
        private const val READ_TIMEOUT_MS = 30000L
    }

    override fun queueSize(): Long = pendingUploads.values.sumOf { it.size }.toLong()

    override suspend fun doUpload() {
        if (!samsungHealthSDK.isSamsungHealthAvailable()) {
            aapsLogger.warn(LTag.NSCLIENT, "Samsung Health not available for sync.")
            rxBus.send(EventSamsungHealthNewLog("WARNING", "Samsung Health not available. Cannot upload."))
            return
        }

        synchronized(sync) {
            if (running) {
                aapsLogger.info(LTag.NSCLIENT, "Samsung Health sync already running, skipping")
                return
            }
            running = true
        }

        try {
            aapsLogger.info(LTag.NSCLIENT, "Starting Samsung Health cursor-based sync")
            rxBus.send(EventSamsungHealthNewLog("UPLOAD", "Starting Samsung Health data upload"))

            val enabledDataTypes = getEnabledDataTypes()
            if (enabledDataTypes.isEmpty()) {
                aapsLogger.info(LTag.NSCLIENT, "No Samsung Health data types enabled")
                rxBus.send(EventSamsungHealthNewLog("INFO", "No data types enabled"))
                return
            }

            // Check permissions with proper suspend function (no race condition)
            val permissionGranted = checkPermissionsWithTimeout(enabledDataTypes)
            if (!permissionGranted) {
                aapsLogger.warn(LTag.NSCLIENT, "Permissions not granted, skipping upload")
                rxBus.send(EventSamsungHealthNewLog("WARNING", "Permissions not granted, skipping upload"))
                return
            }

            uploadSuccessCount.set(0)
            uploadFailureCount.set(0)

            // Process each data type with cursor-based sync
            for (dataType in enabledDataTypes) {
                syncDataType(dataType)
            }

            val successCount = uploadSuccessCount.get()
            val failureCount = uploadFailureCount.get()
            
            rxBus.send(EventSamsungHealthNewLog("UPLOAD", "Sync completed: $successCount succeeded, $failureCount failed"))
            rxBus.send(EventSamsungHealthStatus("Upload completed", true, System.currentTimeMillis(), queueSize()))

        } catch (e: Exception) {
            aapsLogger.error(LTag.NSCLIENT, "Samsung Health upload failed", e)
            rxBus.send(EventSamsungHealthNewLog("ERROR", "Upload failed: ${e.message}"))
        } finally {
            synchronized(sync) {
                running = false
            }
        }
    }

    /**
     * Sync a single data type using cursor-based approach.
     * 
     * Flow:
     * 1. Read last sync cursor (0 = first sync)
     * 2. Calculate time range: cursor -> now
     * 3. Read data from Samsung Health
     * 4. Upload each data point
     * 5. Advance the cursor only past fully uploaded timestamps
     */
    private suspend fun syncDataType(dataType: SamsungHealthDataType) {
        val lastSyncMs = syncState.getLastSyncTimestamp(dataType)
        val nowMs = System.currentTimeMillis()
        
        // Calculate start time
        val startMs = if (lastSyncMs == 0L) {
            // First sync: fetch up to MAX_HISTORIC_DAYS of data
            val maxHistoricMs = nowMs - TimeUnit.DAYS.toMillis(MAX_HISTORIC_DAYS)
            aapsLogger.info(LTag.NSCLIENT, "First sync for ${dataType.name}, fetching data from ${MAX_HISTORIC_DAYS} days ago")
            rxBus.send(EventSamsungHealthNewLog("SYNC", "First sync for ${dataType.name}, fetching historic data"))
            maxHistoricMs
        } else {
            // Incremental sync: add 1ms to avoid re-uploading the last point
            aapsLogger.info(LTag.NSCLIENT, "Incremental sync for ${dataType.name} from ${dateUtil.dateAndTimeString(lastSyncMs)}")
            lastSyncMs + 1
        }
        
        // Convert to LocalDateTime for SDK
        val startTime = LocalDateTime.ofInstant(Instant.ofEpochMilli(startMs), ZoneId.systemDefault())
        val endTime = LocalDateTime.ofInstant(Instant.ofEpochMilli(nowMs), ZoneId.systemDefault())
        
        // Read data with timeout
        val dataList = readDataWithTimeout(dataType, startTime, endTime)
        
        if (dataList == null) {
            aapsLogger.error(LTag.NSCLIENT, "Timeout or error reading ${dataType.name}")
            rxBus.send(EventSamsungHealthNewLog("ERROR", "Failed to read ${dataType.name}"))
            return
        }
        
        if (dataList.isEmpty()) {
            aapsLogger.info(LTag.NSCLIENT, "No new data for ${dataType.name}")
            return
        }
        
        aapsLogger.info(LTag.NSCLIENT, "Read ${dataList.size} new records for ${dataType.name}")
        rxBus.send(EventSamsungHealthNewLog("READ", "Found ${dataList.size} new records for ${dataType.name}"))
        
        // Sort by timestamp to ensure we process in order
        val sortedData = dataList.sortedBy { it.timestamp }
        
        // Only complete timestamp groups may be skipped by the next incremental read.
        var maxSuccessfulTimestamp = lastSyncMs
        var successCount = 0

        for ((timestamp, records) in sortedData.groupBy { it.timestamp }) {
            var groupSucceeded = true
            for (data in records) {
                if (uploadToNightscoutAndWait(data)) {
                    successCount++
                    uploadSuccessCount.incrementAndGet()
                } else {
                    uploadFailureCount.incrementAndGet()
                    aapsLogger.warn(LTag.NSCLIENT, "Upload failed for ${data.dataType.name} at ${dateUtil.dateAndTimeString(data.timestamp)}")
                    groupSucceeded = false
                    break
                }
            }
            if (!groupSucceeded) break
            maxSuccessfulTimestamp = maxOf(maxSuccessfulTimestamp, timestamp)
        }
        
        // Update cursor ONLY if we successfully uploaded at least one item
        if (maxSuccessfulTimestamp > lastSyncMs) {
            syncState.setLastSyncTimestamp(dataType, maxSuccessfulTimestamp)
            aapsLogger.info(LTag.NSCLIENT, "Updated ${dataType.name} cursor to ${dateUtil.dateAndTimeString(maxSuccessfulTimestamp)}")
            rxBus.send(EventSamsungHealthNewLog("SUCCESS", "Uploaded $successCount/${dataList.size} records for ${dataType.name}"))
        }
    }

    /**
     * Read data with proper timeout and suspend handling.
     */
    private suspend fun readDataWithTimeout(
        dataType: SamsungHealthDataType,
        startTime: LocalDateTime,
        endTime: LocalDateTime
    ): List<SamsungHealthData>? {
        return withTimeoutOrNull(READ_TIMEOUT_MS) {
            suspendCancellableCoroutine { continuation ->
                samsungHealthSDK.readDataWithTimeRange(dataType, startTime, endTime, object : SamsungHealthDataReadCallback {
                    override fun onDataRead(dataType: SamsungHealthDataType, dataList: List<SamsungHealthData>) {
                        if (continuation.isActive) {
                            continuation.resume(dataList)
                        }
                    }

                    override fun onReadFailed(dataType: SamsungHealthDataType, error: String) {
                        aapsLogger.error(LTag.NSCLIENT, "Read failed for ${dataType.name}: $error")
                        if (continuation.isActive) {
                            continuation.resume(null)
                        }
                    }
                })
            }
        }
    }

    /**
     * Check permissions with proper coroutine handling (fixes the race condition).
     */
    private suspend fun checkPermissionsWithTimeout(enabledDataTypes: List<SamsungHealthDataType>): Boolean {
        aapsLogger.info(LTag.NSCLIENT, "Checking permissions for ${enabledDataTypes.size} data types")
        rxBus.send(EventSamsungHealthNewLog("PERMISSION", "Checking permissions for ${enabledDataTypes.size} data types"))
        
        return withTimeoutOrNull(PERMISSION_TIMEOUT_MS) {
            suspendCancellableCoroutine { continuation ->
                // Pass null for activity since we're in background - this will only check existing permissions
                // Actual permission requests should be triggered from the Fragment when user opens Samsung Health settings
                samsungHealthSDK.requestPermissions(enabledDataTypes, null, object : SamsungHealthPermissionCallback {
                    override fun onPermissionsGranted(dataTypes: List<SamsungHealthDataType>) {
                        aapsLogger.info(LTag.NSCLIENT, "Permissions granted for: ${dataTypes.map { it.name }}")
                        rxBus.send(EventSamsungHealthNewLog("SUCCESS", "Permissions granted for ${dataTypes.size} data types"))
                        if (continuation.isActive) {
                            continuation.resume(true)
                        }
                    }

                    override fun onPermissionsDenied(dataTypes: List<SamsungHealthDataType>) {
                        aapsLogger.warn(LTag.NSCLIENT, "Permissions denied for: ${dataTypes.map { it.name }}")
                        rxBus.send(EventSamsungHealthNewLog("WARNING", "Permissions denied. Please grant access in Samsung Health app"))
                        if (continuation.isActive) {
                            continuation.resume(false)
                        }
                    }
                })
            }
        } ?: run {
            aapsLogger.error(LTag.NSCLIENT, "Permission check timed out")
            rxBus.send(EventSamsungHealthNewLog("ERROR", "Permission check timed out"))
            false
        }
    }

    /**
     * Upload a single data point to Nightscout and wait for confirmation.
     * Returns true if upload was successful.
     */
    private suspend fun uploadToNightscoutAndWait(samsungHealthData: SamsungHealthData): Boolean {
        val nsClient = activePlugin.activeNsClient
        if (nsClient == null) {
            aapsLogger.error(LTag.NSCLIENT, "NSClient is not available for upload")
            rxBus.send(EventSamsungHealthNewLog("ERROR", "NSClient not available - cannot upload to Nightscout"))
            return false
        }

        return try {
            // Create a device status entry with unique identifier for deduplication
            val deviceStatus = createDeviceStatusFromSamsungHealthData(samsungHealthData)
            val dataPair = DataSyncSelector.PairDeviceStatus(deviceStatus, samsungHealthData.timestamp)
            
            // Upload using NSClient
            val uploaded = nsClient.nsAdd("devicestatus", dataPair, "Samsung Health ${samsungHealthData.dataType.name}")
            if (uploaded) {
                aapsLogger.debug(LTag.NSCLIENT, "Uploaded ${samsungHealthData.dataType.name}: ${samsungHealthData.value} at ${dateUtil.dateAndTimeString(samsungHealthData.timestamp)}")
            } else {
                aapsLogger.error(LTag.NSCLIENT, "Nightscout rejected ${samsungHealthData.dataType.name} at ${dateUtil.dateAndTimeString(samsungHealthData.timestamp)}")
            }
            uploaded
        } catch (e: Exception) {
            aapsLogger.error(LTag.NSCLIENT, "Failed to upload Samsung Health data", e)
            false
        }
    }

    fun startPeriodicSync() {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        // Get the user-configured sync interval (default 5 minutes, range 1-60)
        val syncIntervalMinutes = preferences.get(IntKey.SamsungHealthSyncInterval).toLong()

        // WorkManager periodic minimum is 15 minutes. To achieve shorter intervals, self-reschedule a one-time work.
        val inputData = Data.Builder()
            .putBoolean("periodic", true)
            .build()

        val nextWorkRequest = OneTimeWorkRequest.Builder(SamsungHealthDataSyncWorker::class.java)
            .setConstraints(constraints)
            .setInitialDelay(syncIntervalMinutes, TimeUnit.MINUTES)
            .setInputData(inputData)
            .addTag("SamsungHealthPeriodicSync")
            .build()

        WorkManager.getInstance(context).enqueueUniqueWork(
            "SamsungHealthPeriodicSync",
            ExistingWorkPolicy.REPLACE,
            nextWorkRequest
        )

        aapsLogger.info(LTag.NSCLIENT, "Scheduled Samsung Health periodic sync in $syncIntervalMinutes minutes")
        rxBus.send(EventSamsungHealthNewLog("SYNC", "Scheduled next periodic sync in $syncIntervalMinutes minutes"))
    }

    fun stopPeriodicSync() {
        WorkManager.getInstance(context).cancelUniqueWork("SamsungHealthPeriodicSync")
        aapsLogger.info(LTag.NSCLIENT, "Stopped Samsung Health periodic sync")
        rxBus.send(EventSamsungHealthNewLog("SYNC", "Stopped periodic sync"))
    }

    /**
     * Get the configured sync interval in minutes.
     */
    fun getSyncIntervalMinutes(): Int {
        return preferences.get(IntKey.SamsungHealthSyncInterval)
    }

    private fun createDeviceStatusFromSamsungHealthData(samsungHealthData: SamsungHealthData): DS {
        return DS(
            timestamp = samsungHealthData.timestamp,
            uploaderBattery = 100,
            isCharging = null
        ).apply {
            device = "SamsungHealth"
            
            // Create Samsung Health JSON with unique identifier for server-side dedup
            val samsungHealthJson = org.json.JSONObject().apply {
                // Include unique ID for server-side deduplication
                put("id", samsungHealthData.id)
                put("dataType", samsungHealthData.dataType.name)
                put("displayName", samsungHealthData.dataType.displayName)
                put("value", samsungHealthData.value)
                samsungHealthData.unit?.let { put("unit", it) }
                samsungHealthData.endTime?.let { put("endTime", it) }
                
                // Add series data if available (for continuous measurements)
                samsungHealthData.seriesData?.let { series ->
                    val seriesArray = org.json.JSONArray()
                    series.forEach { dataPoint ->
                        val pointJson = org.json.JSONObject().apply {
                            put("timestamp", dataPoint.timestamp)
                            put("value", dataPoint.value)
                            dataPoint.unit?.let { put("unit", it) }
                            dataPoint.extraData?.let { extra ->
                                extra.forEach { (key, value) ->
                                    put(key, value)
                                }
                            }
                        }
                        seriesArray.put(pointJson)
                    }
                    put("seriesData", seriesArray)
                }
                
                // Add extra data
                samsungHealthData.extraData?.let { extra ->
                    extra.forEach { (key, value) ->
                        when (value) {
                            is List<*> -> {
                                val array = org.json.JSONArray()
                                value.forEach { item ->
                                    when (item) {
                                        is SleepSessionData -> {
                                            val sessionJson = org.json.JSONObject().apply {
                                                put("startTime", item.startTime)
                                                put("endTime", item.endTime)
                                                val stagesArray = org.json.JSONArray()
                                                item.stages.forEach { stage ->
                                                    val stageJson = org.json.JSONObject().apply {
                                                        put("stageType", stage.stageType)
                                                        put("startTime", stage.startTime)
                                                        put("endTime", stage.endTime)
                                                    }
                                                    stagesArray.put(stageJson)
                                                }
                                                put("stages", stagesArray)
                                            }
                                            array.put(sessionJson)
                                        }
                                        is ExerciseSessionData -> {
                                            val sessionJson = org.json.JSONObject().apply {
                                                put("startTime", item.startTime)
                                                put("endTime", item.endTime)
                                                put("exerciseType", item.exerciseType)
                                                item.calories?.let { put("calories", it) }
                                                item.duration?.let { put("duration", it) }
                                                item.distance?.let { put("distance", it) }
                                            }
                                            array.put(sessionJson)
                                        }
                                        is ExerciseLocationData -> {
                                            val locationJson = org.json.JSONObject().apply {
                                                put("latitude", item.latitude)
                                                put("longitude", item.longitude)
                                                item.altitude?.let { put("altitude", it) }
                                                put("timestamp", item.timestamp)
                                            }
                                            array.put(locationJson)
                                        }
                                        else -> array.put(item.toString())
                                    }
                                }
                                put(key, array)
                            }
                            else -> put(key, value)
                        }
                    }
                }
            }
            
            samsungHealth = samsungHealthJson.toString()
            
            // Debug logging for sleep data uploads
            if (samsungHealthData.dataType == SamsungHealthDataType.SLEEP) {
                aapsLogger.info(LTag.NSCLIENT, "SLEEP_UPLOAD_DEBUG: Created device status with samsungHealth JSON:")
                aapsLogger.info(LTag.NSCLIENT, "SLEEP_UPLOAD_DEBUG: $samsungHealth")
            }
        }
    }

    private fun getEnabledDataTypes(): List<SamsungHealthDataType> {
        val enabledTypes = mutableListOf<SamsungHealthDataType>()

        if (preferences.get(BooleanKey.SamsungHealthUploadSteps)) enabledTypes.add(SamsungHealthDataType.STEPS)
        if (preferences.get(BooleanKey.SamsungHealthUploadHeartRate)) enabledTypes.add(SamsungHealthDataType.HEART_RATE)
        if (preferences.get(BooleanKey.SamsungHealthUploadSleep)) enabledTypes.add(SamsungHealthDataType.SLEEP)
        if (preferences.get(BooleanKey.SamsungHealthUploadExercise)) enabledTypes.add(SamsungHealthDataType.EXERCISE)
        if (preferences.get(BooleanKey.SamsungHealthUploadBloodPressure)) enabledTypes.add(SamsungHealthDataType.BLOOD_PRESSURE)
        if (preferences.get(BooleanKey.SamsungHealthUploadBloodGlucose)) enabledTypes.add(SamsungHealthDataType.BLOOD_GLUCOSE)
        if (preferences.get(BooleanKey.SamsungHealthUploadOxygenSaturation)) enabledTypes.add(SamsungHealthDataType.OXYGEN_SATURATION)
        if (preferences.get(BooleanKey.SamsungHealthUploadBodyComposition)) enabledTypes.add(SamsungHealthDataType.BODY_COMPOSITION)
        if (preferences.get(BooleanKey.SamsungHealthUploadWater)) enabledTypes.add(SamsungHealthDataType.WATER_INTAKE)
        if (preferences.get(BooleanKey.SamsungHealthUploadBodyTemperature)) enabledTypes.add(SamsungHealthDataType.BODY_TEMPERATURE)
        if (preferences.get(BooleanKey.SamsungHealthUploadSkinTemperature)) enabledTypes.add(SamsungHealthDataType.SKIN_TEMPERATURE)
        if (preferences.get(BooleanKey.SamsungHealthUploadFloorsClimbed)) enabledTypes.add(SamsungHealthDataType.FLOORS_CLIMBED)
        if (preferences.get(BooleanKey.SamsungHealthUploadExerciseLocation)) enabledTypes.add(SamsungHealthDataType.EXERCISE_LOCATION)
        if (preferences.get(BooleanKey.SamsungHealthUploadUserProfile)) enabledTypes.add(SamsungHealthDataType.USER_PROFILE)
        
        return enabledTypes
    }

    override fun resetToNextFullSync() {
        aapsLogger.info(LTag.NSCLIENT, "Resetting Samsung Health sync state for full resync")
        syncState.resetAllSyncState()
        rxBus.send(EventSamsungHealthNewLog("SYNC", "Reset sync state - next sync will fetch all historic data"))
    }

    override fun profileReceived(timestamp: Long) {
        // Not applicable for Samsung Health sync
    }
}