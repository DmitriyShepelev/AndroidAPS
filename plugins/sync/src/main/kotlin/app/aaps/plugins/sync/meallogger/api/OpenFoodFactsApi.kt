package app.aaps.plugins.sync.meallogger.api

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

/**
 * Open Food Facts API client for food database access
 * https://world.openfoodfacts.org/
 * 
 * This is the best free, open-source food database with excellent US coverage
 * and barcode scanning support.
 */
@Singleton
class OpenFoodFactsApi @Inject constructor() : FoodDatabaseApi {
    
    override fun getDatabaseName(): String = "Open Food Facts"
    
    override fun supportsBarcodeLookup(): Boolean = true
    
    companion object {
        private const val BASE_URL = "https://world.openfoodfacts.org"
        private const val US_URL = "https://us.openfoodfacts.org"
        private const val USER_AGENT = "AndroidAPS MealLogger - https://github.com/nightscout/AndroidAPS"
        private const val TIMEOUT_MS = 15000
    }
    
    /**
     * Search for food products by name/query
     */
    override suspend fun searchProducts(
        query: String,
        page: Int,
        pageSize: Int
    ): Result<FoodSearchResult> = searchProducts(query, page, pageSize, "united-states")
    
    /**
     * Search for food products by name/query with country filter
     */
    suspend fun searchProducts(
        query: String,
        page: Int = 1,
        pageSize: Int = 20,
        countryFilter: String = "united-states"
    ): Result<FoodSearchResult> = withContext(Dispatchers.IO) {
        try {
            val encodedQuery = URLEncoder.encode(query, "UTF-8")
            val url = "$BASE_URL/cgi/search.pl?search_terms=$encodedQuery&search_simple=1&action=process&json=1&page=$page&page_size=$pageSize&countries_tags_en=$countryFilter"
            
            val connection = URL(url).openConnection() as HttpURLConnection
            connection.apply {
                requestMethod = "GET"
                setRequestProperty("User-Agent", USER_AGENT)
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
            }
            
            val responseCode = connection.responseCode
            if (responseCode != HttpURLConnection.HTTP_OK) {
                return@withContext Result.failure(Exception("HTTP error: $responseCode"))
            }
            
            val response = connection.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(response)
            
            val products = mutableListOf<FoodProduct>()
            val productsArray = json.optJSONArray("products") ?: return@withContext Result.success(
                FoodSearchResult(emptyList(), 0, page, pageSize)
            )
            
            for (i in 0 until productsArray.length()) {
                val productJson = productsArray.getJSONObject(i)
                parseProduct(productJson)?.let { products.add(it) }
            }
            
            val totalCount = json.optInt("count", products.size)
            
            Result.success(FoodSearchResult(products, totalCount, page, pageSize))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
    
    /**
     * Get product by barcode (UPC/EAN)
     */
    override suspend fun getProductByBarcode(barcode: String): Result<FoodProduct> = withContext(Dispatchers.IO) {
        try {
            val url = "$BASE_URL/api/v2/product/$barcode.json"
            
            val connection = URL(url).openConnection() as HttpURLConnection
            connection.apply {
                requestMethod = "GET"
                setRequestProperty("User-Agent", USER_AGENT)
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
            }
            
            val responseCode = connection.responseCode
            if (responseCode != HttpURLConnection.HTTP_OK) {
                return@withContext Result.failure(Exception("Product not found (HTTP $responseCode)"))
            }
            
            val response = connection.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(response)
            
            val status = json.optInt("status", 0)
            if (status != 1) {
                return@withContext Result.failure(Exception("Product not found in database"))
            }
            
            val productJson = json.optJSONObject("product")
                ?: return@withContext Result.failure(Exception("Invalid product data"))
            
            val product = parseProduct(productJson)
                ?: return@withContext Result.failure(Exception("Could not parse product nutrition data"))
            
            Result.success(product)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
    
    /**
     * Parse product JSON to FoodProduct model
     */
    private fun parseProduct(json: JSONObject): FoodProduct? {
        val barcode = json.optString("code", json.optString("_id", ""))
        if (barcode.isEmpty()) return null
        
        val name = json.optString("product_name", "")
            .ifEmpty { json.optString("product_name_en", "") }
        if (name.isEmpty()) return null
        
        val nutriments = json.optJSONObject("nutriments") ?: return null
        
        // Get per-serving values if available, otherwise use per 100g
        val servingSize = json.optString("serving_size", "").takeIf { it.isNotEmpty() }
        val hasServingData = nutriments.has("energy-kcal_serving") || nutriments.has("carbohydrates_serving")
        
        // Always parse per-100g values for gram calculations
        val nutritionPer100g = NutritionData(
            calories = nutriments.optDouble("energy-kcal_100g", nutriments.optDouble("energy_100g", 0.0) / 4.184),
            carbohydrate = nutriments.optDouble("carbohydrates_100g", 0.0),
            protein = nutriments.optDouble("proteins_100g", 0.0),
            totalFat = nutriments.optDouble("fat_100g", 0.0),
            fiber = nutriments.optDouble("fiber_100g").takeIf { !it.isNaN() },
            sugar = nutriments.optDouble("sugars_100g").takeIf { !it.isNaN() },
            sodium = nutriments.optDouble("sodium_100g").takeIf { !it.isNaN() }?.times(1000),
            saturatedFat = nutriments.optDouble("saturated-fat_100g").takeIf { !it.isNaN() },
            transFat = nutriments.optDouble("trans-fat_100g").takeIf { !it.isNaN() },
            cholesterol = nutriments.optDouble("cholesterol_100g").takeIf { !it.isNaN() }?.times(1000),
            potassium = nutriments.optDouble("potassium_100g").takeIf { !it.isNaN() }?.times(1000),
            vitaminA = nutriments.optDouble("vitamin-a_100g").takeIf { !it.isNaN() },
            vitaminC = nutriments.optDouble("vitamin-c_100g").takeIf { !it.isNaN() },
            calcium = nutriments.optDouble("calcium_100g").takeIf { !it.isNaN() }?.times(1000),
            iron = nutriments.optDouble("iron_100g").takeIf { !it.isNaN() }?.times(1000)
        )
        
        // Use per-serving values as primary nutrition if available
        val nutrition = if (hasServingData) {
            NutritionData(
                calories = nutriments.optDouble("energy-kcal_serving", nutriments.optDouble("energy_serving", 0.0) / 4.184),
                carbohydrate = nutriments.optDouble("carbohydrates_serving", 0.0),
                protein = nutriments.optDouble("proteins_serving", 0.0),
                totalFat = nutriments.optDouble("fat_serving", 0.0),
                fiber = nutriments.optDouble("fiber_serving").takeIf { !it.isNaN() },
                sugar = nutriments.optDouble("sugars_serving").takeIf { !it.isNaN() },
                sodium = nutriments.optDouble("sodium_serving").takeIf { !it.isNaN() }?.times(1000), // Convert g to mg
                saturatedFat = nutriments.optDouble("saturated-fat_serving").takeIf { !it.isNaN() },
                transFat = nutriments.optDouble("trans-fat_serving").takeIf { !it.isNaN() },
                cholesterol = nutriments.optDouble("cholesterol_serving").takeIf { !it.isNaN() }?.times(1000),
                potassium = nutriments.optDouble("potassium_serving").takeIf { !it.isNaN() }?.times(1000),
                vitaminA = nutriments.optDouble("vitamin-a_serving").takeIf { !it.isNaN() },
                vitaminC = nutriments.optDouble("vitamin-c_serving").takeIf { !it.isNaN() },
                calcium = nutriments.optDouble("calcium_serving").takeIf { !it.isNaN() }?.times(1000),
                iron = nutriments.optDouble("iron_serving").takeIf { !it.isNaN() }?.times(1000)
            )
        } else {
            // Use per 100g values as primary nutrition
            nutritionPer100g
        }
        
        return FoodProduct(
            barcode = barcode,
            name = name,
            brand = json.optString("brands", "").takeIf { it.isNotEmpty() },
            imageUrl = json.optString("image_front_url", "").takeIf { it.isNotEmpty() }
                ?: json.optString("image_url", "").takeIf { it.isNotEmpty() },
            servingSize = servingSize,
            servingSizeGrams = parseServingSizeGrams(servingSize),
            nutrition = nutrition,
            nutritionPer100g = nutritionPer100g,
            isNutritionPer100g = !hasServingData,
            ingredients = json.optString("ingredients_text", "").takeIf { it.isNotEmpty() },
            allergens = json.optString("allergens", "").takeIf { it.isNotEmpty() },
            nutriScore = json.optString("nutriscore_grade", "").takeIf { it.isNotEmpty() }
        )
    }
    
    /**
     * Parse serving size string to grams
     */
    private fun parseServingSizeGrams(servingSize: String?): Double? {
        if (servingSize.isNullOrBlank()) return null
        
        // Try to extract numeric value and unit
        val regex = """(\d+(?:\.\d+)?)\s*(g|ml|oz|cup|tbsp|tsp)?""".toRegex(RegexOption.IGNORE_CASE)
        val match = regex.find(servingSize) ?: return null
        
        val value = match.groupValues[1].toDoubleOrNull() ?: return null
        val unit = match.groupValues.getOrNull(2)?.lowercase() ?: "g"
        
        return when (unit) {
            "g", "ml" -> value
            "oz" -> value * 28.35
            "cup" -> value * 236.59
            "tbsp" -> value * 14.79
            "tsp" -> value * 4.93
            else -> value
        }
    }
}
