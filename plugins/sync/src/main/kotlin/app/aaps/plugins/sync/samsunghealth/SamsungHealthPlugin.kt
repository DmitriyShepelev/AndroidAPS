package app.aaps.plugins.sync.samsunghealth

import android.app.Activity
import android.content.Context
import android.os.Handler
import androidx.preference.PreferenceScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.AapsSchedulers
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.sync.DataSyncSelector
import app.aaps.core.interfaces.sync.Sync
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.Preferences
import app.aaps.plugins.sync.R
import app.aaps.plugins.sync.samsunghealth.events.EventSamsungHealthNewLog
import app.aaps.plugins.sync.samsunghealth.events.EventSamsungHealthStatus
import app.aaps.plugins.sync.samsunghealth.models.SamsungHealthDataType
import app.aaps.plugins.sync.samsunghealth.workers.SamsungHealthDataSyncWorker
import app.aaps.plugins.sync.samsunghealth.interfaces.SamsungHealthSDKInterface
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkManager
import androidx.preference.PreferenceCategory
import androidx.preference.SwitchPreferenceCompat
import io.reactivex.rxjava3.disposables.CompositeDisposable
import io.reactivex.rxjava3.kotlin.plusAssign
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SamsungHealthPlugin @Inject constructor(
    aapsLogger: AAPSLogger,
    private val aapsSchedulers: AapsSchedulers,
    private val rxBus: RxBus,
    rh: ResourceHelper,
    private val context: Context,
    private val preferences: Preferences,
    private val samsungHealthObserver: SamsungHealthObserver,
    private val samsungDataSyncSelector: DataSyncSelectorSamsungHealth,
    private val samsungHealthSDK: SamsungHealthSDKInterface
) : Sync, PluginBase(
    PluginDescription()
        .mainType(PluginType.SYNC)
        .fragmentClass(SamsungHealthFragment::class.java.name)
        .pluginIcon(app.aaps.core.ui.R.drawable.ic_nightscout_syncs) // Placeholder icon
        .pluginName(R.string.samsung_health_title)
        .shortName(R.string.samsung_health_short_name)
        .preferencesId(R.xml.pref_samsung_health)
        .description(R.string.description_samsung_health),
    aapsLogger, rh
) {

    private val disposable = CompositeDisposable()
    private lateinit var runLoop: Runnable
    private var handler: Handler? = null
    val listLog: MutableList<EventSamsungHealthNewLog> = ArrayList()
    val dataSyncSelector: DataSyncSelector get() = samsungDataSyncSelector
    override val hasWritePermission: Boolean get() = true
    override val connected: Boolean get() = isInitialized

    private var isInitialized = false
    private var currentActivity: Activity? = null

    override val status: String
        get() = when {
            !isEnabled() -> "Disabled"
            !isInitialized -> "Not initialized"
            !samsungHealthSDK.isSamsungHealthAvailable() -> "Samsung Health not available"
            else -> "Connected"
        }

    override fun onStart() {
        super.onStart()
        if (isEnabled()) {
            initializeSamsungHealth()
        }
    }

    override fun onStop() {
        super.onStop()
        stopSamsungHealth()
        disposable.clear()
    }

    private fun initializeSamsungHealth() {
        try {
            aapsLogger.info(LTag.NSCLIENT, "Initializing Samsung Health")
            
            // Check if Samsung Health is available before attempting initialization
            if (!samsungHealthSDK.isSamsungHealthAvailable()) {
                val errorMessage = "Samsung Health app not available (likely running in emulator)"
                aapsLogger.warn(LTag.NSCLIENT, errorMessage)
                rxBus.send(EventSamsungHealthNewLog("WARN", errorMessage))
                rxBus.send(EventSamsungHealthStatus("Not available", false))
                return
            }

            samsungHealthSDK.initialize(context, object : app.aaps.plugins.sync.samsunghealth.interfaces.SamsungHealthConnectionCallback {
                override fun onConnected() {
                    aapsLogger.info(LTag.NSCLIENT, "Samsung Health connected")
                    isInitialized = true
                    samsungHealthObserver.initialize()
                    
                    // Request permissions for enabled data types
                    requestPermissionsForEnabledDataTypes()
                    
                    // Start periodic sync only if enabled in preferences
                    if (preferences.get(BooleanKey.SamsungHealthAutoUploadEnabled)) {
                        samsungDataSyncSelector.startPeriodicSync()
                    }
                    
                    rxBus.send(EventSamsungHealthNewLog("CONNECT", "Samsung Health connected"))
                    rxBus.send(EventSamsungHealthStatus("Connected", true))
                }

                override fun onConnectionFailed(error: String) {
                    aapsLogger.error(LTag.NSCLIENT, "Samsung Health connection failed: $error")
                    isInitialized = false
                    rxBus.send(EventSamsungHealthNewLog("ERROR", error))
                    rxBus.send(EventSamsungHealthStatus(error, false))
                }

                override fun onDisconnected() {
                    aapsLogger.info(LTag.NSCLIENT, "Samsung Health disconnected")
                    isInitialized = false
                    samsungHealthObserver.stopAllObserving()
                    
                    // Stop periodic sync when disconnected
                    samsungDataSyncSelector.stopPeriodicSync()
                    
                    rxBus.send(EventSamsungHealthNewLog("DISCONNECT", "Samsung Health disconnected"))
                    rxBus.send(EventSamsungHealthStatus("Disconnected", false))
                }
            })
        } catch (e: Exception) {
            aapsLogger.error(LTag.NSCLIENT, "Failed to initialize Samsung Health", e)
            val errorMessage = when (e) {
                is SecurityException -> "Permission denied. Please grant Samsung Health permissions."
                is UnsupportedOperationException -> "Samsung Health not supported on this device"
                else -> "Failed to initialize: ${e.message}"
            }
            rxBus.send(EventSamsungHealthNewLog("ERROR", errorMessage))
            rxBus.send(EventSamsungHealthStatus(errorMessage, false))
        }
    }
    
    private fun requestPermissionsForEnabledDataTypes() {
        val enabledDataTypes = getEnabledDataTypes()
        if (enabledDataTypes.isEmpty()) {
            aapsLogger.info(LTag.NSCLIENT, "No data types enabled, skipping permission request")
            rxBus.send(EventSamsungHealthNewLog("INFO", "No data types enabled"))
            return
        }
        
        aapsLogger.info(LTag.NSCLIENT, "Requesting permissions for: ${enabledDataTypes.map { it.name }}")
        rxBus.send(EventSamsungHealthNewLog("PERMISSION", "Requesting permissions for ${enabledDataTypes.size} data types"))
        
        samsungHealthSDK.requestPermissions(enabledDataTypes, currentActivity, object : app.aaps.plugins.sync.samsunghealth.interfaces.SamsungHealthPermissionCallback {
            override fun onPermissionsGranted(dataTypes: List<app.aaps.plugins.sync.samsunghealth.models.SamsungHealthDataType>) {
                aapsLogger.info(LTag.NSCLIENT, "Samsung Health permissions granted for: ${dataTypes.map { it.name }}")
                rxBus.send(EventSamsungHealthNewLog("SUCCESS", "Permissions granted for ${dataTypes.size} data types"))
                startObserving()
            }

            override fun onPermissionsDenied(dataTypes: List<app.aaps.plugins.sync.samsunghealth.models.SamsungHealthDataType>) {
                aapsLogger.warn(LTag.NSCLIENT, "Samsung Health permissions denied for: ${dataTypes.map { it.name }}")
                rxBus.send(EventSamsungHealthNewLog("ERROR", "Permissions denied. Please grant access in Samsung Health app"))
                rxBus.send(EventSamsungHealthStatus("Permissions denied", false))
            }
        })
    }

    private fun stopSamsungHealth() {
        if (isInitialized) {
            samsungHealthObserver.stopAllObserving()
            // Stop periodic sync when stopping the plugin
            samsungDataSyncSelector.stopPeriodicSync()
            isInitialized = false
        }
    }

    private fun startObserving() {
        val enabledDataTypes = getEnabledDataTypes()
        if (enabledDataTypes.isNotEmpty()) {
            samsungHealthObserver.startObserving(enabledDataTypes)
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

    override fun preprocessPreferences(preferenceFragment: androidx.preference.PreferenceFragmentCompat) {
        super.preprocessPreferences(preferenceFragment)
        // Preferences are already defined in pref_samsung_health.xml
        // No need to add them dynamically to avoid duplication
    }
    


    fun doUpload() {
        if (!isEnabled() || !isInitialized) return
        
        val workRequest = OneTimeWorkRequest.Builder(SamsungHealthDataSyncWorker::class.java)
            .addTag("SamsungHealthSync")
            .build()
        
        WorkManager.getInstance(context)
            .enqueueUniqueWork("SamsungHealthSync", ExistingWorkPolicy.REPLACE, workRequest)
    }

    fun doFullSync() {
        doUpload()
    }

    fun clearLogs() {
        listLog.clear()
    }

    fun startPeriodicSync() {
        if (isEnabled() && isInitialized) {
            samsungDataSyncSelector.startPeriodicSync()
        }
    }

    fun stopPeriodicSync() {
        samsungDataSyncSelector.stopPeriodicSync()
    }

    /**
     * Set the current activity for permission requests.
     * Should be called from Fragment's onResume/onPause.
     */
    fun setCurrentActivity(activity: Activity?) {
        currentActivity = activity
        // If we're setting an activity and permissions haven't been granted yet, try requesting them
        if (activity != null && isInitialized) {
            requestPermissionsForEnabledDataTypes()
        }
    }
}