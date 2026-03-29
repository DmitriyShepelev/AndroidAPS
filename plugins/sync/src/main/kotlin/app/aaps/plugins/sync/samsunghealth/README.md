# Samsung Health Data API Implementation

This document provides comprehensive documentation for the enhanced Samsung Health Data API implementation in AndroidAPS.

## Overview

The Samsung Health integration allows AndroidAPS to read health data from Samsung Health app and sync it to Nightscout. The implementation provides robust data reading capabilities with support for various health metrics, aggregation, change detection, and comprehensive error handling.

## Features

### ✅ Implemented Features

- **Comprehensive Data Types**: Support for 18 different health data types
- **Multiple Reading Methods**: Basic reading, time-range reading, aggregation, and change detection
- **Robust Error Handling**: Specific Samsung Health exceptions with detailed error messages
- **Permission Management**: Proper permission handling with user-friendly callbacks
- **Async Operations**: All operations use coroutines for non-blocking execution
- **Data Conversion**: Automatic conversion from Samsung Health format to AndroidAPS format
- **Logging**: Comprehensive logging for debugging and monitoring

### 📊 Supported Data Types

| Data Type | Samsung Health ID | Description | Aggregation Support |
|-----------|------------------|-------------|-------------------|
| STEPS | com.samsung.health.step_count | Daily step count | ✅ |
| HEART_RATE | com.samsung.health.heart_rate | Heart rate measurements | ✅ |
| SLEEP | com.samsung.health.sleep | Sleep duration and stages | ❌ |
| EXERCISE | com.samsung.health.exercise | Exercise sessions | ❌ |
| BLOOD_PRESSURE | com.samsung.health.blood_pressure | Blood pressure readings | ❌ |
| BLOOD_GLUCOSE | com.samsung.health.blood_glucose | Blood glucose levels | ❌ |
| OXYGEN_SATURATION | com.samsung.health.oxygen_saturation | SpO2 measurements | ❌ |
| BODY_COMPOSITION | com.samsung.health.body_composition | Weight, body fat, etc. | ❌ |
| NUTRITION | com.samsung.health.nutrition | Calorie and nutrient intake | ✅ |
| WATER_INTAKE | com.samsung.health.water | Water consumption | ✅ |
| BODY_TEMPERATURE | com.samsung.health.body_temperature | Body temperature readings | ❌ |
| SKIN_TEMPERATURE | com.samsung.health.skin_temperature | Skin temperature readings | ❌ |
| FLOORS_CLIMBED | com.samsung.health.floors_climbed | Floors climbed count | ✅ |
| ACTIVE_CALORIES_BURNED | com.samsung.health.active_calories_burned | Active calories burned | ✅ |
| ACTIVE_TIME | com.samsung.health.active_time | Active time duration | ✅ |
| EXERCISE_LOCATION | com.samsung.health.exercise_location | Exercise GPS locations | ❌ |
| SWIMMING_LOG | com.samsung.health.swimming_log | Swimming session data | ❌ |
| EXERCISE_SESSION | com.samsung.health.exercise_session | Detailed exercise sessions | ❌ |

## API Methods

### Core Interface Methods

#### `initialize(context: Context, callback: SamsungHealthConnectionCallback)`
Initializes the Samsung Health SDK connection.

```kotlin
samsungHealthSDK.initialize(context) { 
    onConnected -> { /* Handle successful connection */ }
    onConnectionFailed -> { /* Handle connection failure */ }
    onDisconnected -> { /* Handle disconnection */ }
}
```

#### `readData(dataType: SamsungHealthDataType, callback: SamsungHealthDataReadCallback)`
Reads health data for the last 24 hours (default behavior).

```kotlin
samsungHealthSDK.readData(SamsungHealthDataType.STEPS) { 
    onDataRead -> { dataType, dataList -> /* Process data */ }
    onReadFailed -> { dataType, error -> /* Handle error */ }
}
```

#### `readDataWithTimeRange(dataType, startTime, endTime, callback)`
Reads health data for a specific time range.

```kotlin
val startTime = LocalDateTime.now().minusDays(7)
val endTime = LocalDateTime.now()
samsungHealthSDK.readDataWithTimeRange(SamsungHealthDataType.HEART_RATE, startTime, endTime, callback)
```

#### `readAggregatedData(dataType, startTime, endTime, callback)`
Reads daily aggregated data (summaries) for the specified time range.

```kotlin
samsungHealthSDK.readAggregatedData(SamsungHealthDataType.STEPS, startTime, endTime, callback)
```

#### `readChangedData(dataType, sinceTimestamp, callback)`
Reads only data that has changed since the specified timestamp (efficient for incremental sync).

```kotlin
val lastSyncTime = System.currentTimeMillis() - (24 * 60 * 60 * 1000) // 24 hours ago
samsungHealthSDK.readChangedData(SamsungHealthDataType.BLOOD_GLUCOSE, lastSyncTime, callback)
```

#### `requestPermissions(dataTypes, callback)`
Requests permissions for the specified data types.

```kotlin
val dataTypes = listOf(SamsungHealthDataType.STEPS, SamsungHealthDataType.HEART_RATE)
samsungHealthSDK.requestPermissions(dataTypes) { 
    onPermissionsGranted -> { /* Start reading data */ }
    onPermissionsDenied -> { /* Handle permission denial */ }
}
```

#### `startObserving(dataTypes, callback)`
Starts continuous monitoring for data changes.

```kotlin
samsungHealthSDK.startObserving(dataTypes) { dataType, data ->
    // Handle new data point
}
```

## Data Structure

### SamsungHealthData

```kotlin
data class SamsungHealthData(
    val dataType: SamsungHealthDataType,
    val timestamp: Long,
    val value: Double,
    val unit: String? = null,
    val extraData: Map<String, Any>? = null
)
```

### Example Data Points

#### Steps Data
```kotlin
SamsungHealthData(
    dataType = SamsungHealthDataType.STEPS,
    timestamp = 1640995200000L,
    value = 8500.0,
    unit = "steps"
)
```

#### Blood Pressure Data
```kotlin
SamsungHealthData(
    dataType = SamsungHealthDataType.BLOOD_PRESSURE,
    timestamp = 1640995200000L,
    value = 120.0, // systolic
    unit = "mmHg",
    extraData = mapOf(
        "systolic" to 120.0,
        "diastolic" to 80.0
    )
)
```

#### Sleep Data
```kotlin
SamsungHealthData(
    dataType = SamsungHealthDataType.SLEEP,
    timestamp = 1640995200000L,
    value = 480.0, // minutes
    unit = "minutes",
    extraData = mapOf(
        "stage" to "DEEP"
    )
)
```

## Error Handling

The implementation provides comprehensive error handling with specific Samsung Health exceptions:

### HealthDataException
Thrown when Samsung Health API encounters an error:
```kotlin
try {
    // Samsung Health API call
} catch (e: HealthDataException) {
    aapsLogger.error(LTag.NSCLIENT, "Samsung Health API error: ${e.message}", e)
}
```

### SecurityException
Thrown when permissions are denied:
```kotlin
try {
    // Samsung Health API call
} catch (e: SecurityException) {
    aapsLogger.error(LTag.NSCLIENT, "Permission denied: ${e.message}", e)
}
```

### General Exception Handling
```kotlin
samsungHealthSDK.readData(dataType, object : SamsungHealthDataReadCallback {
    override fun onDataRead(dataType: SamsungHealthDataType, dataList: List<SamsungHealthData>) {
        // Success - process data
    }

    override fun onReadFailed(dataType: SamsungHealthDataType, error: String) {
        // Handle specific error
        when {
            error.contains("permission") -> { /* Request permissions */ }
            error.contains("not available") -> { /* Samsung Health not installed */ }
            else -> { /* Generic error handling */ }
        }
    }
})
```

## Usage Examples

### Basic Data Reading
```kotlin
// Read steps for the last 24 hours
samsungHealthSDK.readData(SamsungHealthDataType.STEPS) { dataType, dataList ->
    dataList.forEach { data ->
        println("Steps: ${data.value} at ${data.timestamp}")
    }
}
```

### Historical Data Analysis
```kotlin
// Read heart rate data for the last week
val startTime = LocalDateTime.now().minusDays(7)
val endTime = LocalDateTime.now()
samsungHealthSDK.readDataWithTimeRange(SamsungHealthDataType.HEART_RATE, startTime, endTime) { dataType, dataList ->
    val average = dataList.map { it.value }.average()
    println("Average heart rate over 7 days: $average bpm")
}
```

### Daily Aggregated Data
```kotlin
// Get daily step totals for the last month
val startTime = LocalDateTime.now().minusDays(30)
val endTime = LocalDateTime.now()
samsungHealthSDK.readAggregatedData(SamsungHealthDataType.STEPS, startTime, endTime) { dataType, dataList ->
    dataList.forEach { dailyData ->
        val date = LocalDateTime.ofEpochSecond(dailyData.timestamp / 1000, 0, ZoneOffset.UTC)
        println("Steps on ${date.toLocalDate()}: ${dailyData.value}")
    }
}
```

### Incremental Sync
```kotlin
// Read only new data since last sync
val lastSyncTime = getLastSyncTimestamp() // Your implementation
samsungHealthSDK.readChangedData(SamsungHealthDataType.BLOOD_GLUCOSE, lastSyncTime) { dataType, dataList ->
    dataList.forEach { newData ->
        // Process only new data points
        uploadToNightscout(newData)
    }
    updateLastSyncTimestamp(System.currentTimeMillis())
}
```

### Continuous Monitoring
```kotlin
// Monitor critical health metrics
val criticalMetrics = listOf(
    SamsungHealthDataType.HEART_RATE,
    SamsungHealthDataType.BLOOD_GLUCOSE,
    SamsungHealthDataType.BLOOD_PRESSURE
)

samsungHealthSDK.startObserving(criticalMetrics) { dataType, data ->
    when (dataType) {
        SamsungHealthDataType.HEART_RATE -> {
            if (data.value > 100) {
                // Alert for high heart rate
            }
        }
        SamsungHealthDataType.BLOOD_GLUCOSE -> {
            if (data.value > 180 || data.value < 70) {
                // Alert for abnormal glucose
            }
        }
        // Handle other metrics...
    }
}
```

## Best Practices

### 1. Permission Management
- Always check permissions before reading data
- Request permissions in batches for better user experience
- Handle permission denials gracefully

### 2. Error Handling
- Implement retry logic for transient failures
- Log errors with sufficient detail for debugging
- Provide user-friendly error messages

### 3. Data Synchronization
- Use `readChangedData` for efficient incremental sync
- Store last sync timestamps for each data type
- Implement proper conflict resolution

### 4. Performance Optimization
- Use aggregation for large time ranges
- Limit concurrent data reading operations
- Cache frequently accessed data

### 5. Battery Optimization
- Use `startObserving` judiciously
- Implement proper cleanup in `stopObserving`
- Consider data reading frequency

## Troubleshooting

### Common Issues

#### Samsung Health Not Available
```
Error: Samsung Health not available on this device
```
**Solution**: Ensure Samsung Health app is installed and updated.

#### Permission Denied
```
Error: No permission to read [data_type]
```
**Solution**: Request permissions using `requestPermissions()` method.

#### No Data Available
```
Retrieved 0 data points for [data_type]
```
**Solution**: Check if the data type is supported and if there's actual data in Samsung Health.

#### API Errors
```
Samsung Health API error: [error_message]
```
**Solution**: Check Samsung Health app version and SDK compatibility.

### Debug Logging

Enable detailed logging to troubleshoot issues:
```kotlin
aapsLogger.info(LTag.NSCLIENT, "Reading Samsung Health data for ${dataType.name}")
aapsLogger.error(LTag.NSCLIENT, "Samsung Health error: ${e.message}", e)
```

## Integration with AndroidAPS

The Samsung Health data is integrated with AndroidAPS through:

1. **Data Reading**: Various health metrics are read from Samsung Health
2. **Data Conversion**: Samsung Health format is converted to AndroidAPS format
3. **Nightscout Upload**: Data is uploaded to Nightscout via NSClient plugin
4. **Device Status**: Health data is included in device status entries

### Nightscout Integration

Health data is uploaded to Nightscout as device status entries:
```kotlin
val deviceStatus = createDeviceStatusFromSamsungHealthData(samsungHealthData)
nsClient.nsAdd("devicestatus", deviceStatus, "Samsung Health upload")
```

## Future Enhancements

### Planned Features
- [ ] Real-time data streaming
- [ ] Advanced data filtering
- [ ] Custom data aggregation
- [ ] Data export functionality
- [ ] Health insights and recommendations

### Potential Data Types
- [ ] Stress level measurements
- [ ] Menstrual cycle tracking
- [ ] Medication reminders
- [ ] Custom health metrics

## References

- [Samsung Health Data SDK Documentation](https://developer.samsung.com/health/data/api-reference/index.html)
- [Samsung Health Data Types](https://developer.samsung.com/health/data/api-reference/-shd/com.samsung.android.sdk.health.data.request/-data-type/index.html)
- [AndroidAPS Documentation](https://androidaps.readthedocs.io/)
- [Nightscout Documentation](https://nightscout.github.io/)

## Support

For issues and questions:
1. Check the troubleshooting section above
2. Review the Samsung Health SDK documentation
3. Check AndroidAPS logs for detailed error messages
4. Report issues to the AndroidAPS development team
