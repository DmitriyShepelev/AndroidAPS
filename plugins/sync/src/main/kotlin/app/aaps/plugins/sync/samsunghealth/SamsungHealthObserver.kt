package app.aaps.plugins.sync.samsunghealth

import android.content.Context
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.plugins.sync.samsunghealth.events.EventSamsungHealthNewLog
import app.aaps.plugins.sync.samsunghealth.interfaces.SamsungHealthSDKInterface
import app.aaps.plugins.sync.samsunghealth.models.SamsungHealthData
import app.aaps.plugins.sync.samsunghealth.models.SamsungHealthDataType
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SamsungHealthObserver @Inject constructor(
    private val context: Context,
    private val aapsLogger: AAPSLogger,
    private val rxBus: RxBus,
    private val samsungHealthSDK: SamsungHealthSDKInterface
) {

    private var isInitialized = false

    fun initialize() {
        if (isInitialized) return
        
        samsungHealthSDK.initialize(context, object : app.aaps.plugins.sync.samsunghealth.interfaces.SamsungHealthConnectionCallback {
            override fun onConnected() {
                aapsLogger.info(LTag.NSCLIENT, "Samsung Health Observer initialized")
                isInitialized = true
            }

            override fun onConnectionFailed(error: String) {
                aapsLogger.error(LTag.NSCLIENT, "Samsung Health Observer initialization failed: $error")
                rxBus.send(EventSamsungHealthNewLog("ERROR", "Observer initialization failed: $error"))
            }

            override fun onDisconnected() {
                aapsLogger.info(LTag.NSCLIENT, "Samsung Health Observer disconnected")
                isInitialized = false
            }
        })
    }

    fun startObserving(dataTypes: List<SamsungHealthDataType>) {
        if (!isInitialized) {
            aapsLogger.warn(LTag.NSCLIENT, "Cannot start observing - not initialized")
            return
        }

        samsungHealthSDK.startObserving(dataTypes, object : app.aaps.plugins.sync.samsunghealth.interfaces.SamsungHealthDataCallback {
            override fun onDataChanged(dataType: SamsungHealthDataType, data: SamsungHealthData) {
                aapsLogger.info(LTag.NSCLIENT, "Samsung Health data changed: ${dataType.name}")
                rxBus.send(EventSamsungHealthNewLog("DATA_CHANGE", "Data changed for: ${dataType.name}"))
                
                // Send the data to the sync selector via a custom event
                rxBus.send(EventSamsungHealthNewLog("DATA", "New data: ${dataType.name} = ${data.value} ${data.unit}"))
            }
        })
        
        dataTypes.forEach { dataType ->
            aapsLogger.info(LTag.NSCLIENT, "Started observing ${dataType.name}")
            rxBus.send(EventSamsungHealthNewLog("OBSERVER", "Started observing ${dataType.name}"))
        }
    }

    fun stopAllObserving() {
        samsungHealthSDK.stopObserving()
        aapsLogger.info(LTag.NSCLIENT, "Stopped all observing")
        rxBus.send(EventSamsungHealthNewLog("OBSERVER", "Stopped all observing"))
    }
}