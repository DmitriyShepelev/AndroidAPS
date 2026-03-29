package app.aaps.plugins.sync.meallogger.api

import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * API client for communicating with the AndroidAPS Backend for AI-suggested meal doses.
 * This is a standalone client to avoid circular dependencies with other plugins.
 */
@Singleton
class MealLoggerBackendApi @Inject constructor() {

    private val client = OkHttpClient.Builder()
        .connectTimeout(120, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .build()

    private val defaultBaseUrl = "https://your-backend.example.com"
    private var baseUrl: String = defaultBaseUrl
    
    // Session management
    private var currentSessionId: String? = null
    
    // Track current in-flight request for cancellation
    @Volatile
    private var currentCall: Call? = null

    fun setBaseUrl(url: String) {
        val newUrl = url.trimEnd('/')
        if (newUrl != baseUrl) {
            baseUrl = newUrl.ifEmpty { defaultBaseUrl }
            currentSessionId = null
        }
    }

    interface MealDoseCallback {
        fun onMealDoseReceived(response: MealDoseResponse)
        fun onMealDoseError(error: String)
    }

    /**
     * Request a meal dose suggestion from the backend.
     * This calls the /meal-dose endpoint which queries recent meals and suggests insulin dosing.
     */
    fun sendMealDoseRequest(mealData: JSONObject, lookbackMinutes: Int = 60, llmModel: String? = null, additionalContext: String? = null, callback: MealDoseCallback) {
        val jsonObject = JSONObject()
        jsonObject.put("lookbackMinutes", lookbackMinutes)
        
        currentSessionId?.let { sessionId ->
            jsonObject.put("sessionId", sessionId)
        }
        
        llmModel?.let { model ->
            jsonObject.put("llmModel", model)
        }

        jsonObject.put("meal", mealData)
        
        additionalContext?.let { context ->
            jsonObject.put("additionalContext", context)
        }

        val mediaType = "application/json; charset=utf-8".toMediaType()
        val requestBody = jsonObject.toString().toRequestBody(mediaType)

        val request = Request.Builder()
            .url("$baseUrl/meal-dose")
            .post(requestBody)
            .addHeader("Content-Type", "application/json")
            .build()

        val call = client.newCall(request)
        currentCall = call
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                currentCall = null
                if (call.isCanceled()) {
                    callback.onMealDoseError("Request cancelled")
                } else {
                    callback.onMealDoseError("Network error: ${e.message}")
                }
            }

            override fun onResponse(call: Call, response: Response) {
                currentCall = null
                val statusCode = response.code
                val rawBody = response.body?.string() ?: ""

                if (!response.isSuccessful) {
                    callback.onMealDoseError("Request failed with status code: $statusCode\nResponse: $rawBody")
                    return
                }

                try {
                    val json = JSONObject(rawBody)
                    
                    // Update session ID if returned
                    val newSessionId = json.optString("sessionId", "")
                    if (newSessionId.isNotEmpty()) {
                        currentSessionId = newSessionId
                    }
                    
                    val mealDoseResponse = MealDoseResponse(
                        success = json.optBoolean("success", false),
                        response = json.optString("response", ""),
                        sessionId = if (json.isNull("sessionId")) null else json.optString("sessionId"),
                        iterations = json.optInt("iterations", 0),
                        toolCallsMade = json.optInt("toolCallsMade", 0),
                        error = if (json.isNull("error")) null else json.optString("error")
                    )
                    
                    callback.onMealDoseReceived(mealDoseResponse)
                } catch (e: JSONException) {
                    callback.onMealDoseError("Invalid response format: $rawBody")
                }
            }
        })
    }

    /**
     * Cancel any in-progress request.
     */
    fun cancelCurrentRequest(): Boolean {
        val call = currentCall
        if (call != null && !call.isCanceled()) {
            call.cancel()
            currentCall = null
            return true
        }
        return false
    }

    fun clearSession() {
        currentSessionId = null
    }
}

/**
 * Response from the /meal-dose endpoint
 */
data class MealDoseResponse(
    val success: Boolean,
    val response: String,
    val sessionId: String?,
    val iterations: Int,
    val toolCallsMade: Int,
    val error: String?
)
