package app.aaps.plugins.sync.samsunghealth.interfaces

import android.app.Activity
import app.aaps.plugins.sync.samsunghealth.models.SamsungHealthData
import app.aaps.plugins.sync.samsunghealth.models.SamsungHealthDataType

/**
 * Interface for Samsung Health SDK operations
 * This allows the plugin to work with either mock or real SDK implementation
 */
interface SamsungHealthSDKInterface {
    
    /**
     * Initialize the Samsung Health SDK
     */
    fun initialize(context: android.content.Context, callback: SamsungHealthConnectionCallback)
    
    /**
     * Start observing data changes for specified data types
     */
    fun startObserving(dataTypes: List<SamsungHealthDataType>, callback: SamsungHealthDataCallback)
    
    /**
     * Stop observing all data types
     */
    fun stopObserving()
    
    /**
     * Read data for a specific data type
     */
    fun readData(dataType: SamsungHealthDataType, callback: SamsungHealthDataReadCallback)
    
    /**
     * Check if Samsung Health app is available
     */
    fun isSamsungHealthAvailable(): Boolean
    
    /**
     * Request permissions for specified data types
     * @param activity Required to display the permission dialog. Pass null to only check existing permissions.
     */
    fun requestPermissions(dataTypes: List<SamsungHealthDataType>, activity: Activity?, callback: SamsungHealthPermissionCallback)
    
    /**
     * Read aggregated data for a specific data type over a time period
     */
    fun readAggregatedData(dataType: SamsungHealthDataType, startTime: java.time.LocalDateTime, endTime: java.time.LocalDateTime, callback: SamsungHealthDataReadCallback)
    
    /**
     * Read changed data since a specific timestamp
     */
    fun readChangedData(dataType: SamsungHealthDataType, sinceTimestamp: Long, callback: SamsungHealthDataReadCallback)
    
    /**
     * Read data with custom time range
     */
    fun readDataWithTimeRange(dataType: SamsungHealthDataType, startTime: java.time.LocalDateTime, endTime: java.time.LocalDateTime, callback: SamsungHealthDataReadCallback)
}

interface SamsungHealthConnectionCallback {
    fun onConnected()
    fun onConnectionFailed(error: String)
    fun onDisconnected()
}

interface SamsungHealthDataCallback {
    fun onDataChanged(dataType: SamsungHealthDataType, data: SamsungHealthData)
}

interface SamsungHealthDataReadCallback {
    fun onDataRead(dataType: SamsungHealthDataType, dataList: List<SamsungHealthData>)
    fun onReadFailed(dataType: SamsungHealthDataType, error: String)
}

interface SamsungHealthPermissionCallback {
    fun onPermissionsGranted(dataTypes: List<SamsungHealthDataType>)
    fun onPermissionsDenied(dataTypes: List<SamsungHealthDataType>)
}
