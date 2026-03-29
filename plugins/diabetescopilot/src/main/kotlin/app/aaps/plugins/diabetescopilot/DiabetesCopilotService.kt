package app.aaps.plugins.diabetescopilot

import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DiabetesCopilotService @Inject constructor() {

    private val client = OkHttpClient.Builder()
        .connectTimeout(120, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            val request = chain.request().newBuilder()
                .header("X-User-Timezone", java.util.TimeZone.getDefault().id)
                .build()
            chain.proceed(request)
        }
        .build()

    private val defaultBaseUrl = "https://your-backend.example.com"
    private var baseUrl: String = defaultBaseUrl
    
    // Session management
    private var currentSessionId: String? = null
    
    // Track current in-flight request for cancellation
    @Volatile
    private var currentCall: Call? = null

    // LLM models cache
    private var cachedLLMModels: List<LLMModel>? = null
    private var llmModelsCacheTime: Long = 0
    private val LLM_MODELS_CACHE_TTL = 5 * 60 * 1000L // 5 minutes cache

    fun setBaseUrl(url: String) {
        val newUrl = url.trimEnd('/')
        if (newUrl != baseUrl) {
            baseUrl = newUrl.ifEmpty { defaultBaseUrl }
            // Clear session and cache when URL changes
            currentSessionId = null
            cachedLLMModels = null
            llmModelsCacheTime = 0
        }
    }

    interface QueryCallback {
        fun onSuccess(response: String, statusCode: Int)
        fun onFailure(error: String, statusCode: Int? = null)
    }


    interface SessionCallback {
        fun onSessionCreated(sessionId: String)
        fun onSessionError(error: String)
    }

    interface SessionHistoryCallback {
        fun onHistoryRetrieved(messages: List<SessionMessage>)
        fun onHistoryError(error: String)
    }

    interface LLMModelsCallback {
        fun onModelsRetrieved(models: List<LLMModel>)
        fun onModelsError(error: String)
    }

    interface MealDoseCallback {
        fun onMealDoseReceived(response: MealDoseResponse)
        fun onMealDoseError(error: String)
    }

    /**
     * Request a meal dose suggestion from the backend.
     * This calls the /meal-dose endpoint which queries recent meals and suggests insulin dosing.
     */
    fun sendMealDoseRequest(lookbackMinutes: Int = 60, llmModel: String? = null, callback: MealDoseCallback) {
        val jsonObject = JSONObject()
        jsonObject.put("lookbackMinutes", lookbackMinutes)
        
        currentSessionId?.let { sessionId ->
            jsonObject.put("sessionId", sessionId)
        }
        
        llmModel?.let { model ->
            jsonObject.put("llmModel", model)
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


    fun createSession(callback: SessionCallback) {
        val request = Request.Builder()
            .url("$baseUrl/sessions")
            .post("".toRequestBody("application/json".toMediaType()))
            .build()

        client.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                callback.onSessionError("Network error: ${e.message}")
            }

            override fun onResponse(call: Call, response: Response) {
                val statusCode = response.code
                val rawBody = response.body?.string() ?: ""

                if (response.isSuccessful) {
                    try {
                        val json = JSONObject(rawBody)
                        val sessionId = json.optString("sessionId", "")
                        if (sessionId.isNotEmpty()) {
                            currentSessionId = sessionId
                            callback.onSessionCreated(sessionId)
                        } else {
                            callback.onSessionError("Invalid session response: $rawBody")
                        }
                    } catch (e: JSONException) {
                        callback.onSessionError("Invalid response format: $rawBody")
                    }
                } else {
                    callback.onSessionError("Session creation failed with status code: $statusCode\nResponse: $rawBody")
                }
            }
        })
    }

    fun getSessionHistory(callback: SessionHistoryCallback, maxMessages: Int = 20) {
        val sessionId = currentSessionId
        if (sessionId == null) {
            callback.onHistoryError("No active session")
            return
        }

        val request = Request.Builder()
            .url("$baseUrl/sessions/$sessionId/history?max=$maxMessages")
            .get()
            .build()

        client.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                callback.onHistoryError("Network error: ${e.message}")
            }

            override fun onResponse(call: Call, response: Response) {
                val statusCode = response.code
                val rawBody = response.body?.string() ?: ""

                if (response.isSuccessful) {
                    try {
                        val json = JSONObject(rawBody)
                        val messagesArray = json.optJSONArray("messages") ?: JSONArray()
                        val messages = mutableListOf<SessionMessage>()
                        
                        for (i in 0 until messagesArray.length()) {
                            val messageJson = messagesArray.getJSONObject(i)
                            val message = SessionMessage(
                                role = messageJson.optString("role", ""),
                                content = messageJson.optString("content", "")
                            )
                            messages.add(message)
                        }
                        
                        callback.onHistoryRetrieved(messages)
                    } catch (e: JSONException) {
                        callback.onHistoryError("Invalid response format: $rawBody")
                    }
                } else {
                    callback.onHistoryError("History retrieval failed with status code: $statusCode\nResponse: $rawBody")
                }
            }
        })
    }

    fun clearSession() {
        currentSessionId = null
    }

    /**
     * Cancel any in-progress query request.
     * @return true if a request was cancelled, false if no request was in progress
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

    /**
     * Check if there is an in-progress request.
     */
    fun isRequestInProgress(): Boolean {
        val call = currentCall
        return call != null && !call.isCanceled() && !call.isExecuted()
    }

    fun deleteSession(callback: QueryCallback) {
        val sessionId = currentSessionId
        if (sessionId == null) {
            callback.onSuccess("No active session to delete", 200)
            return
        }

        val request = Request.Builder()
            .url("$baseUrl/sessions/$sessionId")
            .delete()
            .build()

        client.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                callback.onFailure("Network error: ${e.message}")
            }

            override fun onResponse(call: Call, response: Response) {
                val statusCode = response.code
                val rawBody = response.body?.string() ?: ""

                if (response.isSuccessful) {
                    currentSessionId = null
                    callback.onSuccess("Session deleted successfully", statusCode)
                } else {
                    callback.onFailure("Session deletion failed with status code: $statusCode\nResponse: $rawBody", statusCode)
                }
            }
        })
    }

    fun getAvailableLLMModels(callback: LLMModelsCallback) {
        // Return cached data if still valid
        val now = System.currentTimeMillis()
        cachedLLMModels?.let { cached ->
            if ((now - llmModelsCacheTime) < LLM_MODELS_CACHE_TTL) {
                callback.onModelsRetrieved(cached)
                return
            }
        }

        val request = Request.Builder()
            .url("$baseUrl/llm-models")
            .get()
            .build()

        client.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                // Return stale cache on network error if available
                cachedLLMModels?.let { cached ->
                    callback.onModelsRetrieved(cached)
                    return
                }
                callback.onModelsError("Network error: ${e.message}")
            }

            override fun onResponse(call: Call, response: Response) {
                val statusCode = response.code
                val rawBody = response.body?.string() ?: ""

                if (response.isSuccessful) {
                    try {
                        val json = JSONObject(rawBody)
                        val modelsArray = json.optJSONArray("models") ?: JSONArray()
                        val models = mutableListOf<LLMModel>()
                        
                        for (i in 0 until modelsArray.length()) {
                            val modelJson = modelsArray.getJSONObject(i)
                            val model = LLMModel(
                                    id = modelJson.optString("id", ""),
                                    name = modelJson.optString("name", "")
                                )
                            models.add(model)
                        }
                        
                        // Update cache
                        cachedLLMModels = models
                        llmModelsCacheTime = System.currentTimeMillis()
                        
                        callback.onModelsRetrieved(models)
                    } catch (e: JSONException) {
                        callback.onModelsError("Invalid response format: $rawBody")
                    }
                } else {
                    callback.onModelsError("Models retrieval failed with status code: $statusCode\nResponse: $rawBody")
                }
            }
        })
    }

    fun sendQuery(query: String, llmModel: String? = null, callback: QueryCallback) {
        sendQueryInternal(query, llmModel, callback, true)
    }

    private fun sendQueryInternal(query: String, llmModel: String? = null, callback: QueryCallback, retryOnSessionExpired: Boolean) {
        val jsonObject = JSONObject()
        jsonObject.put("query", query)
        
        // Include session ID if available
        currentSessionId?.let { sessionId ->
            jsonObject.put("sessionId", sessionId)
        }
        
        // Include LLM model if specified
        llmModel?.let { model ->
            jsonObject.put("llmModel", model)
        }

        val mediaType = "application/json; charset=utf-8".toMediaType()
        val requestBody = jsonObject.toString().toRequestBody(mediaType)

        val request = Request.Builder()
            .url("$baseUrl/query")
            .post(requestBody)
            .addHeader("Content-Type", "application/json")
            .build()

        val call = client.newCall(request)
        currentCall = call
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                currentCall = null
                if (call.isCanceled()) {
                    callback.onFailure("Request cancelled", null)
                } else {
                    callback.onFailure("Network error: ${e.message}")
                }
            }

            override fun onResponse(call: Call, response: Response) {
                currentCall = null
                val statusCode = response.code
                val rawBody = response.body?.string() ?: ""

                if (!response.isSuccessful) {
                    // Handle session expiration (404)
                    if (statusCode == 404 && retryOnSessionExpired && currentSessionId != null) {
                        // Session expired, clear it and retry
                        currentSessionId = null
                        sendQueryInternal(query, llmModel, callback, false)
                        return
                    }

                    callback.onFailure("Request failed with status code: $statusCode\nResponse: $rawBody", statusCode)
                    return
                }

                // Update session ID if returned in response
                try {
                    val json = JSONObject(rawBody)
                    val newSessionId = json.optString("sessionId", "")
                    if (newSessionId.isNotEmpty()) {
                        currentSessionId = newSessionId
                    }
                } catch (e: JSONException) {
                    // Ignore JSON parsing error here, formatBackendResponse will handle it or it's not a JSON response
                }

                val formatted = try {
                    formatBackendResponse(rawBody)
                } catch (e: Exception) {
                    rawBody.ifBlank { "(empty response)" }
                }
                callback.onSuccess(formatted, statusCode)
            }
        })
    }

    /**
     * Parse the backend JSON response and extract a user-friendly message.
     * Expected JSON shape from backend /query:
     * {
     *   success: boolean,
     *   response: string,
     *   toolCalls: [ { tool, arguments, result } ]
     * }
     */
    private fun formatBackendResponse(raw: String): String {
        if (raw.isBlank()) return "(no data returned)"
        val json = try { JSONObject(raw) } catch (e: JSONException) { return raw }

        val success = json.optBoolean("success", false)
        val llmAnswer = json.optString("response")
        json.optJSONArray("toolCalls")

        val primaryContent = llmAnswer.ifBlank { 
            "Query succeeded but no detailed answer was returned." 
        }

        val extras = buildString {
            if (!success) append("\n(Status reported as unsuccessful)")
        }

        return (primaryContent + extras).trim()
    }

    fun sendQueryWithReadinessCheck(query: String, llmModel: String? = null, callback: QueryCallback) {
        // Send query directly without readiness check
        sendQuery(query, llmModel, callback)
    }

    fun getSessionId(): String? {
        return currentSessionId
    }
}

data class SessionMessage(
    val role: String,
    val content: String
)

data class LLMModel(
    val id: String,
    val name: String
)

data class MealDoseResponse(
    val success: Boolean,
    val response: String,
    val sessionId: String?,
    val iterations: Int,
    val toolCallsMade: Int,
    val error: String?
)
