package app.aaps.plugins.sync.meallogger.api

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.plugins.sync.meallogger.models.FoodProduct
import app.aaps.plugins.sync.meallogger.models.FoodSearchResult
import app.aaps.plugins.sync.meallogger.models.NutritionData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import javax.inject.Inject
import javax.inject.Singleton
import android.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import java.util.UUID

/**
 * FatSecret Platform API client for food database access
 * https://platform.fatsecret.com/
 * 
 * FatSecret is a popular food database with comprehensive nutritional information.
 * Supports both OAuth 1.0 and OAuth 2.0 authentication methods.
 * 
 * OAuth 1.0: Uses Consumer Key and Consumer Secret with HMAC-SHA1 signature
 * OAuth 2.0: Uses Client Credentials flow (Client ID and Client Secret)
 */
@Singleton
class FatSecretApi @Inject constructor(
    private val aapsLogger: AAPSLogger
) : FoodDatabaseApi {
    
    companion object {
        private const val API_URL = "https://platform.fatsecret.com/rest/server.api"
        private const val TOKEN_URL = "https://oauth.fatsecret.com/connect/token"
        private const val USER_AGENT = "AndroidAPS MealLogger"
        private const val TIMEOUT_MS = 15000
        
        // OAuth 1.0 constants
        private const val OAUTH_SIGNATURE_METHOD = "HMAC-SHA1"
        private const val OAUTH_VERSION = "1.0"
    }
    
    /**
     * OAuth authentication method to use
     */
    enum class OAuthMethod {
        OAUTH_1_0,
        OAUTH_2_0
    }
    
    private var consumerKey: String = ""
    private var consumerSecret: String = ""
    private var oauthMethod: OAuthMethod = OAuthMethod.OAUTH_1_0
    
    // OAuth 2.0: Cached access token
    private var accessToken: String? = null
    private var tokenExpiresAt: Long = 0
    
    /**
     * Set API credentials for OAuth 1.0 (Consumer Key/Secret)
     * This is the recommended method for FatSecret API
     */
    fun setCredentials(consumerKey: String, consumerSecret: String) {
        this.consumerKey = consumerKey
        this.consumerSecret = consumerSecret
        // Default to OAuth 1.0 for new credentials
        this.oauthMethod = OAuthMethod.OAUTH_1_0
        // Clear any cached OAuth 2.0 token
        this.accessToken = null
        this.tokenExpiresAt = 0
    }
    
    /**
     * Set the OAuth method to use
     */
    fun setOAuthMethod(method: OAuthMethod) {
        this.oauthMethod = method
        if (method == OAuthMethod.OAUTH_1_0) {
            // Clear OAuth 2.0 token when switching to OAuth 1.0
            this.accessToken = null
            this.tokenExpiresAt = 0
        }
    }
    
    /**
     * Get the current OAuth method
     */
    fun getOAuthMethod(): OAuthMethod = oauthMethod
    
    override fun getDatabaseName(): String = "FatSecret"
    
    override fun supportsBarcodeLookup(): Boolean = true
    
    // ================== OAuth 1.0 Implementation ==================
    
    /**
     * RFC 3986 percent encoding for OAuth 1.0 signature base string
     * Only unreserved characters (A-Z, a-z, 0-9, -, ., _, ~) are NOT encoded
     */
    private fun percentEncode(value: String): String {
        return URLEncoder.encode(value, "UTF-8")
            .replace("+", "%20")
            .replace("*", "%2A")
            .replace("%7E", "~")
    }
    
    /**
     * Generate OAuth 1.0 signature using HMAC-SHA1
     * 
     * @param httpMethod HTTP method (GET or POST)
     * @param url The request URL
     * @param params All parameters (API + OAuth params) sorted alphabetically
     * @return Base64-encoded HMAC-SHA1 signature
     */
    private fun generateOAuth1Signature(
        httpMethod: String,
        url: String,
        params: Map<String, String>
    ): String {
        // Step 1: Create the signature base string
        // Sort parameters alphabetically by key, then by value
        val sortedParams = params.toSortedMap()
        val normalizedParams = sortedParams.entries.joinToString("&") { (key, value) ->
            "${percentEncode(key)}=${percentEncode(value)}"
        }
        
        val signatureBaseString = listOf(
            httpMethod.uppercase(),
            percentEncode(url),
            percentEncode(normalizedParams)
        ).joinToString("&")
        
        aapsLogger.debug(LTag.MEALLOGGER, "OAuth 1.0 Signature Base String: $signatureBaseString")
        
        // Step 2: Create the signing key
        // Key = Consumer Secret + "&" + Access Secret (empty for 2-legged OAuth)
        val signingKey = "${percentEncode(consumerSecret)}&"
        
        // Step 3: Calculate HMAC-SHA1 signature
        val mac = Mac.getInstance("HmacSHA1")
        val secretKeySpec = SecretKeySpec(signingKey.toByteArray(Charsets.UTF_8), "HmacSHA1")
        mac.init(secretKeySpec)
        val signatureBytes = mac.doFinal(signatureBaseString.toByteArray(Charsets.UTF_8))
        
        // Step 4: Base64 encode the signature
        return Base64.encodeToString(signatureBytes, Base64.NO_WRAP)
    }
    
    /**
     * Generate OAuth 1.0 parameters common to all requests
     */
    private fun generateOAuth1Params(): MutableMap<String, String> {
        return mutableMapOf(
            "oauth_consumer_key" to consumerKey,
            "oauth_signature_method" to OAUTH_SIGNATURE_METHOD,
            "oauth_timestamp" to (System.currentTimeMillis() / 1000).toString(),
            "oauth_nonce" to UUID.randomUUID().toString().replace("-", ""),
            "oauth_version" to OAUTH_VERSION
        )
    }
    
    /**
     * Make an OAuth 1.0 signed request to FatSecret API
     */
    private suspend fun makeOAuth1Request(
        apiParams: Map<String, String>
    ): Result<String> = withContext(Dispatchers.IO) {
        if (consumerKey.isEmpty() || consumerSecret.isEmpty()) {
            return@withContext Result.failure(Exception("FatSecret credentials not configured"))
        }
        
        try {
            // Generate OAuth parameters
            val oauthParams = generateOAuth1Params()
            
            // Combine all parameters for signing
            val allParams = (oauthParams + apiParams).toMutableMap()
            
            // Generate signature
            val signature = generateOAuth1Signature("POST", API_URL, allParams)
            allParams["oauth_signature"] = signature
            
            aapsLogger.debug(LTag.MEALLOGGER, "OAuth 1.0 Request params: $allParams")
            
            // Build request body
            val requestBody = allParams.entries.joinToString("&") { (key, value) ->
                "${URLEncoder.encode(key, "UTF-8")}=${URLEncoder.encode(value, "UTF-8")}"
            }
            
            val connection = URL(API_URL).openConnection() as HttpURLConnection
            connection.apply {
                requestMethod = "POST"
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                setRequestProperty("User-Agent", USER_AGENT)
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                doOutput = true
            }
            
            connection.outputStream.bufferedWriter().use { it.write(requestBody) }
            
            val responseCode = connection.responseCode
            if (responseCode != HttpURLConnection.HTTP_OK) {
                val errorBody = connection.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                aapsLogger.error(LTag.MEALLOGGER, "FatSecret OAuth 1.0 request failed: HTTP $responseCode - $errorBody")
                return@withContext Result.failure(Exception("Request failed: HTTP $responseCode"))
            }
            
            val response = connection.inputStream.bufferedReader().use { it.readText() }
            Result.success(response)
        } catch (e: Exception) {
            aapsLogger.error(LTag.MEALLOGGER, "FatSecret OAuth 1.0 request error", e)
            Result.failure(e)
        }
    }
    
    // ================== OAuth 2.0 Implementation ==================
    
    /**
     * Get OAuth 2.0 access token using client credentials flow
     * For OAuth 2.0, consumerKey is used as Client ID and consumerSecret as Client Secret
     */
    private suspend fun getOAuth2AccessToken(): String? {
        // Return cached token if still valid (with 60 second buffer)
        if (accessToken != null && System.currentTimeMillis() < tokenExpiresAt - 60000) {
            return accessToken
        }
        
        if (consumerKey.isEmpty() || consumerSecret.isEmpty()) {
            aapsLogger.error(LTag.MEALLOGGER, "FatSecret credentials not configured")
            return null
        }
        
        return try {
            val connection = URL(TOKEN_URL).openConnection() as HttpURLConnection
            connection.apply {
                requestMethod = "POST"
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                setRequestProperty("User-Agent", USER_AGENT)
                
                // Basic auth header with client credentials (consumerKey as Client ID)
                val credentials = "$consumerKey:$consumerSecret"
                val basicAuth = Base64.encodeToString(credentials.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
                setRequestProperty("Authorization", "Basic $basicAuth")
                
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                doOutput = true
            }
            
            // Request body
            val body = "grant_type=client_credentials&scope=basic"
            connection.outputStream.bufferedWriter().use { it.write(body) }
            
            val responseCode = connection.responseCode
            if (responseCode != HttpURLConnection.HTTP_OK) {
                val errorBody = connection.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                aapsLogger.error(LTag.MEALLOGGER, "FatSecret token request failed: HTTP $responseCode - $errorBody")
                return null
            }
            
            val response = connection.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(response)
            
            accessToken = json.getString("access_token")
            val expiresIn = json.optLong("expires_in", 86400) // Default 24 hours
            tokenExpiresAt = System.currentTimeMillis() + (expiresIn * 1000)
            
            aapsLogger.debug(LTag.MEALLOGGER, "FatSecret OAuth 2.0 access token obtained, expires in ${expiresIn}s")
            accessToken
        } catch (e: Exception) {
            aapsLogger.error(LTag.MEALLOGGER, "Failed to get FatSecret OAuth 2.0 access token", e)
            null
        }
    }
    
    /**
     * Make an OAuth 2.0 authenticated request to FatSecret API
     */
    private suspend fun makeOAuth2Request(
        apiParams: Map<String, String>
    ): Result<String> = withContext(Dispatchers.IO) {
        val token = getOAuth2AccessToken()
        if (token == null) {
            return@withContext Result.failure(Exception("Failed to authenticate with FatSecret. Please check your API credentials."))
        }
        
        try {
            // Build query string for GET request
            val queryString = apiParams.entries.joinToString("&") { (key, value) ->
                "${URLEncoder.encode(key, "UTF-8")}=${URLEncoder.encode(value, "UTF-8")}"
            }
            val url = "$API_URL?$queryString"
            
            val connection = URL(url).openConnection() as HttpURLConnection
            connection.apply {
                requestMethod = "GET"
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("User-Agent", USER_AGENT)
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
            }
            
            val responseCode = connection.responseCode
            if (responseCode != HttpURLConnection.HTTP_OK) {
                val errorBody = connection.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                aapsLogger.error(LTag.MEALLOGGER, "FatSecret OAuth 2.0 request failed: HTTP $responseCode - $errorBody")
                return@withContext Result.failure(Exception("Request failed: HTTP $responseCode"))
            }
            
            val response = connection.inputStream.bufferedReader().use { it.readText() }
            Result.success(response)
        } catch (e: Exception) {
            aapsLogger.error(LTag.MEALLOGGER, "FatSecret OAuth 2.0 request error", e)
            Result.failure(e)
        }
    }
    
    // ================== Common API Methods ==================
    
    /**
     * Make an authenticated API request using the configured OAuth method
     */
    private suspend fun makeAuthenticatedRequest(
        apiParams: Map<String, String>
    ): Result<String> {
        return when (oauthMethod) {
            OAuthMethod.OAUTH_1_0 -> makeOAuth1Request(apiParams)
            OAuthMethod.OAUTH_2_0 -> makeOAuth2Request(apiParams)
        }
    }
    
    /**
     * Search for food products by name/query
     */
    override suspend fun searchProducts(
        query: String,
        page: Int,
        pageSize: Int
    ): Result<FoodSearchResult> = withContext(Dispatchers.IO) {
        try {
            val pageNumber = (page - 1).coerceAtLeast(0) // FatSecret uses 0-based pages
            val maxResults = pageSize.coerceIn(1, 50) // FatSecret API limit: min 1, max 50
            
            val apiParams = mapOf(
                "method" to "foods.search",
                "search_expression" to query,
                "page_number" to pageNumber.toString(),
                "max_results" to maxResults.toString(),
                "format" to "json"
            )
            
            val responseResult = makeAuthenticatedRequest(apiParams)
            if (responseResult.isFailure) {
                return@withContext Result.failure(responseResult.exceptionOrNull() 
                    ?: Exception("Failed to authenticate with FatSecret. Please check your API credentials."))
            }
            
            val response = responseResult.getOrThrow()
            val json = JSONObject(response)
            
            // Check for API errors
            if (json.has("error")) {
                val error = json.getJSONObject("error")
                val errorMessage = error.optString("message", "Unknown error")
                aapsLogger.error(LTag.MEALLOGGER, "FatSecret API error: $errorMessage")
                return@withContext Result.failure(Exception(errorMessage))
            }
            
            val products = mutableListOf<FoodProduct>()
            val foodsContainer = json.optJSONObject("foods")
            
            if (foodsContainer == null || !foodsContainer.has("food")) {
                return@withContext Result.success(FoodSearchResult(emptyList(), 0, page, pageSize))
            }
            
            // FatSecret returns either a single object or an array
            val foodItems = when {
                foodsContainer.optJSONArray("food") != null -> foodsContainer.getJSONArray("food")
                foodsContainer.optJSONObject("food") != null -> {
                    org.json.JSONArray().apply { put(foodsContainer.getJSONObject("food")) }
                }
                else -> org.json.JSONArray()
            }
            
            for (i in 0 until foodItems.length()) {
                val foodJson = foodItems.getJSONObject(i)
                parseSearchResult(foodJson)?.let { products.add(it) }
            }
            
            val totalResults = foodsContainer.optInt("total_results", products.size)
            
            Result.success(FoodSearchResult(products, totalResults, page, pageSize))
        } catch (e: Exception) {
            aapsLogger.error(LTag.MEALLOGGER, "FatSecret search error", e)
            Result.failure(e)
        }
    }
    
    /**
     * Get product by barcode (UPC/EAN) - uses food.find_id_for_barcode
     */
    override suspend fun getProductByBarcode(barcode: String): Result<FoodProduct> = withContext(Dispatchers.IO) {
        try {
            // First, find the food ID for the barcode
            val barcodeParams = mapOf(
                "method" to "food.find_id_for_barcode",
                "barcode" to barcode,
                "format" to "json"
            )
            
            val barcodeResponseResult = makeAuthenticatedRequest(barcodeParams)
            if (barcodeResponseResult.isFailure) {
                return@withContext Result.failure(Exception("Product not found in database"))
            }
            
            val barcodeResponse = barcodeResponseResult.getOrThrow()
            val barcodeJson = JSONObject(barcodeResponse)
            
            if (barcodeJson.has("error")) {
                return@withContext Result.failure(Exception("Product not found in database"))
            }
            
            val foodIdContainer = barcodeJson.optJSONObject("food_id")
            val foodId = foodIdContainer?.optString("value") ?: barcodeJson.optString("food_id", "")
            
            if (foodId.isEmpty()) {
                return@withContext Result.failure(Exception("Product not found in database"))
            }
            
            // Now get the full food details
            getProductById(foodId, barcode)
        } catch (e: Exception) {
            aapsLogger.error(LTag.MEALLOGGER, "FatSecret barcode lookup error", e)
            Result.failure(e)
        }
    }
    
    /**
     * Get full product details by food ID
     */
    private suspend fun getProductById(foodId: String, barcode: String? = null): Result<FoodProduct> = withContext(Dispatchers.IO) {
        try {
            val apiParams = mapOf(
                "method" to "food.get.v4",
                "food_id" to foodId,
                "format" to "json"
            )
            
            val responseResult = makeAuthenticatedRequest(apiParams)
            if (responseResult.isFailure) {
                return@withContext Result.failure(Exception("Product not found"))
            }
            
            val response = responseResult.getOrThrow()
            val json = JSONObject(response)
            
            if (json.has("error")) {
                val error = json.getJSONObject("error")
                return@withContext Result.failure(Exception(error.optString("message", "Product not found")))
            }
            
            val foodJson = json.optJSONObject("food")
                ?: return@withContext Result.failure(Exception("Invalid product data"))
            
            val product = parseFullProduct(foodJson, barcode)
                ?: return@withContext Result.failure(Exception("Could not parse product nutrition data"))
            
            Result.success(product)
        } catch (e: Exception) {
            aapsLogger.error(LTag.MEALLOGGER, "FatSecret get product error", e)
            Result.failure(e)
        }
    }
    
    /**
     * Parse search result JSON to FoodProduct (limited nutrition info)
     */
    private fun parseSearchResult(json: JSONObject): FoodProduct? {
        val foodId = json.optString("food_id", "")
        if (foodId.isEmpty()) return null
        
        val name = json.optString("food_name", "")
        if (name.isEmpty()) return null
        
        val brand = json.optString("brand_name", "").takeIf { it.isNotEmpty() }
        
        // Parse the food_description which contains basic nutrition info
        // Format: "Per 100g - Calories: 250kcal | Fat: 10.00g | Carbs: 30.00g | Protein: 8.00g"
        val description = json.optString("food_description", "")
        val nutrition = parseDescriptionNutrition(description)
        
        return FoodProduct(
            barcode = "fatsecret_$foodId", // Use food ID as pseudo-barcode
            name = name,
            brand = brand,
            imageUrl = null, // FatSecret search doesn't include images
            servingSize = extractServingFromDescription(description),
            servingSizeGrams = null,
            nutrition = nutrition,
            nutritionPer100g = if (description.contains("Per 100g")) nutrition else null,
            isNutritionPer100g = description.contains("Per 100g"),
            ingredients = null,
            allergens = null,
            nutriScore = null
        )
    }
    
    /**
     * Parse nutrition from FatSecret description string
     */
    private fun parseDescriptionNutrition(description: String): NutritionData {
        val caloriesMatch = """Calories:\s*(\d+(?:\.\d+)?)\s*kcal""".toRegex(RegexOption.IGNORE_CASE).find(description)
        val fatMatch = """Fat:\s*(\d+(?:\.\d+)?)\s*g""".toRegex(RegexOption.IGNORE_CASE).find(description)
        val carbsMatch = """Carbs:\s*(\d+(?:\.\d+)?)\s*g""".toRegex(RegexOption.IGNORE_CASE).find(description)
        val proteinMatch = """Protein:\s*(\d+(?:\.\d+)?)\s*g""".toRegex(RegexOption.IGNORE_CASE).find(description)
        
        return NutritionData(
            calories = caloriesMatch?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0,
            carbohydrate = carbsMatch?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0,
            protein = proteinMatch?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0,
            totalFat = fatMatch?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
        )
    }
    
    /**
     * Extract serving size from description
     */
    private fun extractServingFromDescription(description: String): String? {
        val match = """Per\s+(\d+(?:\.\d+)?\s*\w+)""".toRegex(RegexOption.IGNORE_CASE).find(description)
        return match?.groupValues?.get(1)
    }
    
    /**
     * Parse full product JSON to FoodProduct (complete nutrition info)
     */
    private fun parseFullProduct(json: JSONObject, barcode: String? = null): FoodProduct? {
        val foodId = json.optString("food_id", "")
        if (foodId.isEmpty()) return null
        
        val name = json.optString("food_name", "")
        if (name.isEmpty()) return null
        
        val brand = json.optString("brand_name", "").takeIf { it.isNotEmpty() }
        
        // Get servings
        val servingsContainer = json.optJSONObject("servings") ?: return null
        val servings = when {
            servingsContainer.optJSONArray("serving") != null -> servingsContainer.getJSONArray("serving")
            servingsContainer.optJSONObject("serving") != null -> {
                org.json.JSONArray().apply { put(servingsContainer.getJSONObject("serving")) }
            }
            else -> return null
        }
        
        if (servings.length() == 0) return null
        
        // Find the best serving (prefer "serving" or first one)
        var bestServing: JSONObject? = null
        var per100gServing: JSONObject? = null
        
        for (i in 0 until servings.length()) {
            val serving = servings.getJSONObject(i)
            val servingDesc = serving.optString("serving_description", "").lowercase()
            
            if (servingDesc.contains("100g") || servingDesc.contains("100 g")) {
                per100gServing = serving
            }
            
            if (bestServing == null || 
                servingDesc.contains("serving") || 
                servingDesc == "1 serving") {
                bestServing = serving
            }
        }
        
        val primaryServing = bestServing ?: servings.getJSONObject(0)
        val nutrition = parseServingNutrition(primaryServing)
        val nutritionPer100g = per100gServing?.let { parseServingNutrition(it) }
        
        val servingSize = primaryServing.optString("serving_description", "1 serving")
        val servingSizeGrams = primaryServing.optString("metric_serving_amount", "")
            .toDoubleOrNull()
        
        return FoodProduct(
            barcode = barcode ?: "fatsecret_$foodId",
            name = name,
            brand = brand,
            imageUrl = null,
            servingSize = servingSize,
            servingSizeGrams = servingSizeGrams,
            nutrition = nutrition,
            nutritionPer100g = nutritionPer100g,
            isNutritionPer100g = false,
            ingredients = null,
            allergens = null,
            nutriScore = null
        )
    }
    
    /**
     * Parse nutrition from a serving JSON object
     */
    private fun parseServingNutrition(serving: JSONObject): NutritionData {
        return NutritionData(
            calories = serving.optDouble("calories", 0.0),
            carbohydrate = serving.optDouble("carbohydrate", 0.0),
            protein = serving.optDouble("protein", 0.0),
            totalFat = serving.optDouble("fat", 0.0),
            fiber = serving.optDouble("fiber").takeIf { !it.isNaN() && it > 0 },
            sugar = serving.optDouble("sugar").takeIf { !it.isNaN() && it > 0 },
            sodium = serving.optDouble("sodium").takeIf { !it.isNaN() && it > 0 },
            saturatedFat = serving.optDouble("saturated_fat").takeIf { !it.isNaN() && it > 0 },
            transFat = serving.optDouble("trans_fat").takeIf { !it.isNaN() && it > 0 },
            cholesterol = serving.optDouble("cholesterol").takeIf { !it.isNaN() && it > 0 },
            potassium = serving.optDouble("potassium").takeIf { !it.isNaN() && it > 0 },
            vitaminA = serving.optDouble("vitamin_a").takeIf { !it.isNaN() && it > 0 },
            vitaminC = serving.optDouble("vitamin_c").takeIf { !it.isNaN() && it > 0 },
            calcium = serving.optDouble("calcium").takeIf { !it.isNaN() && it > 0 },
            iron = serving.optDouble("iron").takeIf { !it.isNaN() && it > 0 }
        )
    }
}
