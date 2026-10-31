package app.aaps.plugins.sync.meallogger.api

import app.aaps.plugins.sync.meallogger.models.FoodDataSource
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
 * Open Food Facts API client: free, crowd-sourced packaged foods with broad barcode coverage.
 * https://world.openfoodfacts.org/
 */
@Singleton
class OpenFoodFactsApi @Inject constructor() : FoodDatabaseApi {
    
    override fun getDatabaseName(): String = "Open Food Facts"
    
    companion object {
        private const val BASE_URL = "https://world.openfoodfacts.org"
        private const val USER_AGENT = "AndroidAPS MealLogger - https://github.com/nightscout/AndroidAPS"
        private const val TIMEOUT_MS = 10000
        private const val RETRY_DELAY_MS = 700L
        private const val FIELDS = "code,product_name,product_name_en,brands,serving_size,serving_quantity,nutriments," +
            "image_front_url,image_url,ingredients_text,allergens,nutriscore_grade,serving_quantity_unit"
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
            val encodedCountry = URLEncoder.encode(countryFilter, "UTF-8")
            val url = "$BASE_URL/cgi/search.pl?search_terms=$encodedQuery&search_simple=1&action=process&json=1" +
                "&page=$page&page_size=$pageSize&fields=$FIELDS" +
                "&tagtype_0=countries&tag_contains_0=contains&tag_0=$encodedCountry"
            
            val (responseCode, response) = fetch(url)
            if (responseCode != HttpURLConnection.HTTP_OK || response == null) {
                return@withContext Result.failure(Exception("HTTP error: $responseCode"))
            }
            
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
            val url = "$BASE_URL/api/v2/product/${URLEncoder.encode(barcode.trim(), "UTF-8")}.json?fields=$FIELDS"
            
            val (responseCode, response) = fetch(url)
            if (responseCode != HttpURLConnection.HTTP_OK || response == null) {
                return@withContext Result.failure(Exception("Product not found (HTTP $responseCode)"))
            }
            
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
    
    /** GET with one quick retry when Open Food Facts' gateway is briefly overloaded. */
    private fun fetch(url: String): Pair<Int, String?> {
        repeat(2) { attempt ->
            val connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                setRequestProperty("User-Agent", USER_AGENT)
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
            }
            try {
                val code = connection.responseCode
                if (code == HttpURLConnection.HTTP_OK) return code to connection.inputStream.bufferedReader().use { it.readText() }
                if (attempt == 1 || code !in setOf(502, 503, 504)) return code to null
            } finally {
                connection.disconnect()
            }
            Thread.sleep(RETRY_DELAY_MS)
        }
        return -1 to null
    }
    
    /**
     * Parse product JSON to FoodProduct model
     */
    internal fun parseProduct(json: JSONObject): FoodProduct? {
        val barcode = json.optString("code", json.optString("_id", ""))
        if (barcode.isEmpty()) return null
        
        val name = json.optString("product_name", "")
            .ifEmpty { json.optString("product_name_en", "") }
        if (name.isEmpty()) return null
        
        val nutriments = json.optJSONObject("nutriments") ?: return null
        
        // Each basis is used only if it has every core macro; a missing value must not become 0 g.
        fun basis(suffix: String): NutritionData? {
            fun v(name: String) = nutriments.optDouble("${name}_$suffix").takeIf { !it.isNaN() }
            return NutritionData(
                calories = v("energy-kcal") ?: v("energy")?.div(4.184) ?: return null,
                carbohydrate = v("carbohydrates") ?: return null,
                protein = v("proteins") ?: return null,
                totalFat = v("fat") ?: return null,
                fiber = v("fiber"),
                sugar = v("sugars"),
                sodium = v("sodium")?.times(1000),
                saturatedFat = v("saturated-fat"),
                transFat = v("trans-fat"),
                cholesterol = v("cholesterol")?.times(1000),
                potassium = v("potassium")?.times(1000),
                vitaminA = v("vitamin-a"),
                vitaminC = v("vitamin-c"),
                calcium = v("calcium")?.times(1000),
                iron = v("iron")?.times(1000)
            )
        }
        val per100 = basis("100g")
        val perServing = basis("serving")
        if (per100 == null && perServing == null) return null
        
        // Liquids are reported per 100 mL; without a density their weight is unknown.
        val servingSize = json.optString("serving_size", "").takeIf { it.isNotEmpty() }
        val servingUnit = json.optString("serving_quantity_unit", "").lowercase()
        val isLiquid = servingUnit in setOf("ml", "l", "cl") ||
            (servingUnit.isEmpty() && servingSize != null && Regex("""\d\s*(ml|cl|l|fl)\b""", RegexOption.IGNORE_CASE).containsMatchIn(servingSize) &&
                parseServingSizeGrams(servingSize) == null)
        val servingGrams = when {
            isLiquid -> null
            servingUnit == "g" -> json.optDouble("serving_quantity").takeIf { !it.isNaN() && it > 0 }
            else -> null
        } ?: if (isLiquid) null else parseServingSizeGrams(servingSize)
        val per100g = if (isLiquid) null else per100
        
        var label = servingSize
        var grams = servingGrams
        var isPer100g = false
        val nutrition = when {
            perServing != null -> perServing
            per100g != null && servingGrams != null -> FoodSearchMerger.scale(per100g, servingGrams / 100.0)
            per100g != null -> {
                label = "100 g"; grams = 100.0; isPer100g = true
                per100g
            }
            else -> {
                label = "100 ml"; grams = null
                per100!!
            }
        }
        
        return FoodProduct(
            barcode = barcode,
            name = name,
            brand = json.optString("brands", "").takeIf { it.isNotEmpty() },
            imageUrl = json.optString("image_front_url", "").takeIf { it.isNotEmpty() }
                ?: json.optString("image_url", "").takeIf { it.isNotEmpty() },
            servingSize = label,
            servingSizeGrams = grams,
            nutrition = nutrition,
            nutritionPer100g = per100g,
            isNutritionPer100g = isPer100g,
            ingredients = json.optString("ingredients_text", "").takeIf { it.isNotEmpty() },
            allergens = json.optString("allergens", "").takeIf { it.isNotEmpty() },
            nutriScore = json.optString("nutriscore_grade", "").takeIf { it.isNotEmpty() },
            dataSource = FoodDataSource.OPEN_FOOD_FACTS
        )
    }
    
    /**
     * Parse a serving weight in grams; volume units (ml, cup, tbsp) have no reliable weight and return null.
     */
    private fun parseServingSizeGrams(servingSize: String?): Double? {
        if (servingSize.isNullOrBlank()) return null
        val regex = """(\d+(?:\.\d+)?)\s*(g|oz)\b""".toRegex(RegexOption.IGNORE_CASE)
        val match = regex.findAll(servingSize).lastOrNull() ?: return null
        val value = match.groupValues[1].toDoubleOrNull()?.takeIf { it > 0 } ?: return null
        return if (match.groupValues[2].equals("oz", ignoreCase = true)) value * 28.3495 else value
    }
}
