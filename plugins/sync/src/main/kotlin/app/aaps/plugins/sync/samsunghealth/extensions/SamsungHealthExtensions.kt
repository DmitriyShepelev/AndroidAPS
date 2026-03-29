package app.aaps.plugins.sync.samsunghealth.extensions

import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.plugins.sync.samsunghealth.models.SamsungHealthData
import org.json.JSONArray
import org.json.JSONObject

/**
 * Extension functions to convert Samsung Health data to Nightscout format
 */

fun SamsungHealthData.toNightscoutDeviceStatus(dateUtil: DateUtil): JSONObject {
    return JSONObject().apply {
        put("created_at", dateUtil.toISOString(timestamp))
        put("date", timestamp) // Epoch timestamp in milliseconds for proper time-based filtering
        put("utcOffset", dateUtil.getTimeZoneOffsetMinutes(timestamp)) // UTC offset in minutes (e.g., -300 for EST)
        put("device", "SamsungHealth")
        put("uploaderBattery", 100) // Placeholder, actual battery not available via SDK
        put("samsungHealth", JSONObject().apply {
            put("dataType", dataType.name)
            put("displayName", dataType.displayName)
            put("value", value)
            unit?.let { put("unit", it) }
            put("startTime", timestamp) // Measurement start time (epoch ms)
            put("startTimeLocal", dateUtil.toISOString(timestamp)) // Human-readable local time (ISO 8601)
            endTime?.let { 
                put("endTime", it)
                put("endTimeLocal", dateUtil.toISOString(it)) // Human-readable local time (ISO 8601)
            }
            extraData?.let { extra ->
                extra.forEach { (key, value) ->
                    put(key, value)
                }
            }
            seriesData?.let { series ->
                put("seriesData", JSONArray().apply {
                    series.forEach { point ->
                        put(JSONObject().apply {
                            put("timestamp", point.timestamp)
                            put("value", point.value)
                            point.unit?.let { put("unit", it) }
                            point.extraData?.let { extra ->
                                extra.forEach { (key, value) ->
                                    put(key, value)
                                }
                            }
                        })
                    }
                })
            }
        })
    }
}