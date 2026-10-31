package app.aaps.plugins.sync.meallogger.api

import app.aaps.core.interfaces.sharedPreferences.SP
import app.aaps.plugins.sync.meallogger.models.FoodDataSource
import app.aaps.plugins.sync.meallogger.models.FoodProduct
import app.aaps.plugins.sync.meallogger.models.FoodSearchResult
import app.aaps.plugins.sync.meallogger.models.NutritionData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * USDA FoodData Central: lab-analyzed generic foods (Foundation, SR Legacy, FNDDS) and
 * manufacturer-submitted US branded labels with UPC/GTIN codes.
 * https://fdc.nal.usda.gov/api-guide
 */
@Singleton
class UsdaFoodDataCentralApi @Inject constructor(
    private val sp: SP
) : FoodDatabaseApi {

    companion object {
        const val KEY_USDA_API_KEY = "meal_logger_usda_api_key"
        const val DEMO_KEY = "DEMO_KEY"
        private const val BASE_URL = "https://api.nal.usda.gov/fdc/v1"
        private const val TIMEOUT_MS = 10000
        private const val RATE_LIMIT_BACKOFF_MS = 10 * 60 * 1000L
        private const val KJ_PER_KCAL = 4.184

        internal fun parseSearchResponse(json: JSONObject): List<FoodProduct> {
            val foods = json.optJSONArray("foods") ?: return emptyList()
            return (0 until foods.length()).mapNotNull { i -> foods.optJSONObject(i)?.let(::parseFood) }
        }

        internal fun parseFood(json: JSONObject): FoodProduct? {
            val source = when (json.optString("dataType")) {
                "Foundation" -> FoodDataSource.USDA_FOUNDATION
                "SR Legacy" -> FoodDataSource.USDA_SR_LEGACY
                "Survey (FNDDS)" -> FoodDataSource.USDA_SURVEY
                "Branded" -> FoodDataSource.USDA_BRANDED
                else -> return null
            }
            val fdcId = json.optLong("fdcId", 0L).takeIf { it > 0 } ?: return null
            val description = json.optString("description").trim().takeIf { it.isNotEmpty() } ?: return null
            val per100 = parseNutrients(json.optJSONArray("foodNutrients")) ?: return null

            val gtin = json.optString("gtinUpc").filter(Char::isDigit).takeIf { it.length in 8..14 }
            val brand = json.optString("brandName").trim().ifEmpty { json.optString("brandOwner").trim() }
                .takeIf { it.isNotEmpty() }?.let(::tidyCase)

            // Branded liquids are reported per 100 mL; without a density their weight is unknown.
            var servingAmount: Double? = null
            var servingUnit = "g"
            if (source == FoodDataSource.USDA_BRANDED) {
                val size = json.optDouble("servingSize")
                when (json.optString("servingSizeUnit").lowercase(Locale.US)) {
                    "g", "grm" -> servingUnit = "g"
                    "ml", "mlt" -> servingUnit = "ml"
                    else -> servingUnit = ""
                }
                if (servingUnit.isNotEmpty() && !size.isNaN() && size > 0) servingAmount = size
            }
            val isVolume = servingAmount != null && servingUnit == "ml"

            val household = json.optString("householdServingFullText").trim().takeIf { it.isNotEmpty() }
                ?.lowercase(Locale.US)
            val servingLabel = when {
                servingAmount != null && household != null -> "$household (${formatAmount(servingAmount)} $servingUnit)"
                servingAmount != null -> "${formatAmount(servingAmount)} $servingUnit"
                else -> "100 g"
            }

            return FoodProduct(
                barcode = gtin ?: "usda_$fdcId",
                name = tidyCase(description),
                brand = brand,
                servingSize = servingLabel,
                servingSizeGrams = if (isVolume) null else servingAmount ?: 100.0,
                nutrition = if (servingAmount != null) scale(per100, servingAmount / 100.0) else per100,
                nutritionPer100g = if (isVolume) null else per100,
                isNutritionPer100g = servingAmount == null,
                ingredients = json.optString("ingredients").trim().takeIf { it.isNotEmpty() },
                dataSource = source
            )
        }

        /** Search results report every nutrient per 100 g, including branded foods. */
        private fun parseNutrients(nutrients: JSONArray?): NutritionData? {
            if (nutrients == null) return null
            val values = mutableMapOf<String, Pair<Double, String>>()
            for (i in 0 until nutrients.length()) {
                val nutrient = nutrients.optJSONObject(i) ?: continue
                val number = nutrient.optString("nutrientNumber").ifEmpty {
                    nutrient.optJSONObject("nutrient")?.optString("number").orEmpty()
                }
                val value = nutrient.optDouble("value", nutrient.optDouble("amount"))
                if (number.isEmpty() || value.isNaN()) continue
                val unit = nutrient.optString("unitName").ifEmpty {
                    nutrient.optJSONObject("nutrient")?.optString("unitName").orEmpty()
                }.uppercase(Locale.US)
                if (number !in values) values[number] = value to unit
            }

            fun get(vararg numbers: String): Double? = numbers.firstNotNullOfOrNull { values[it]?.first }
            fun kcal(number: String): Double? = values[number]?.let { (value, unit) -> if (unit == "KJ") value / KJ_PER_KCAL else value }

            val calories = kcal("208") ?: kcal("957") ?: kcal("958") ?: values["268"]?.first?.div(KJ_PER_KCAL)
            val carbohydrate = get("205", "205.2")
            val protein = get("203")
            val fat = get("204", "298")
            // A missing macro must not become 0 g; skip incomplete records so complete sources are used instead.
            if (calories == null || carbohydrate == null || protein == null || fat == null) return null

            return NutritionData(
                calories = calories,
                carbohydrate = carbohydrate,
                protein = protein,
                totalFat = fat,
                fiber = get("291"),
                sugar = get("269", "269.3"),
                sodium = get("307"),
                saturatedFat = get("606"),
                transFat = get("605"),
                cholesterol = get("601"),
                potassium = get("306"),
                vitaminA = get("320"),
                vitaminC = get("401"),
                calcium = get("301"),
                iron = get("303")
            )
        }

        private fun scale(n: NutritionData, factor: Double) = n.copy(
            calories = n.calories * factor,
            carbohydrate = n.carbohydrate * factor,
            protein = n.protein * factor,
            totalFat = n.totalFat * factor,
            fiber = n.fiber?.times(factor),
            sugar = n.sugar?.times(factor),
            sodium = n.sodium?.times(factor),
            saturatedFat = n.saturatedFat?.times(factor),
            transFat = n.transFat?.times(factor),
            cholesterol = n.cholesterol?.times(factor),
            potassium = n.potassium?.times(factor),
            vitaminA = n.vitaminA?.times(factor),
            vitaminC = n.vitaminC?.times(factor),
            calcium = n.calcium?.times(factor),
            iron = n.iron?.times(factor)
        )

        /** Branded descriptions are usually ALL CAPS; convert those to title case for readability. */
        internal fun tidyCase(text: String): String {
            val letters = text.filter(Char::isLetter)
            if (letters.isEmpty() || letters.count(Char::isUpperCase) < letters.length * 0.8) return text
            val result = StringBuilder(text.length)
            var startOfWord = true
            for (ch in text.lowercase(Locale.US)) {
                result.append(if (startOfWord && ch.isLetter()) ch.titlecaseChar() else ch)
                startOfWord = ch.isWhitespace() || ch in ",(/-&"
            }
            return result.toString()
        }

        private fun formatAmount(value: Double): String =
            if (value % 1.0 == 0.0) value.toLong().toString() else String.format(Locale.US, "%.1f", value)

        /** USDA stores UPC-A codes as 12 digits; scanners often add a leading zero (EAN-13). */
        internal fun barcodeQuery(barcode: String): String {
            val digits = barcode.filter(Char::isDigit)
            return if (digits.length == 13 && digits.startsWith("0")) digits.substring(1) else digits
        }
    }

    @Volatile private var rateLimitedUntil = 0L

    override fun getDatabaseName(): String = "USDA FoodData Central"

    private fun apiKey(): String = sp.getString(KEY_USDA_API_KEY, "").trim().ifEmpty { DEMO_KEY }

    fun isUsingDemoKey(): Boolean = apiKey() == DEMO_KEY

    override suspend fun searchProducts(query: String, page: Int, pageSize: Int): Result<FoodSearchResult> =
        request(query, page, pageSize.coerceIn(1, 200), dataTypes = null).map { json ->
            val products = parseSearchResponse(json)
            FoodSearchResult(products, json.optInt("totalHits", products.size), page, pageSize)
        }

    override suspend fun getProductByBarcode(barcode: String): Result<FoodProduct> {
        val target = FoodSearchMerger.gtinKey(barcode)
            ?: return Result.failure(Exception("Invalid barcode"))
        return request(barcodeQuery(barcode), 1, 10, "Branded").mapCatching { json ->
            parseSearchResponse(json).firstOrNull { FoodSearchMerger.gtinKey(it.barcode) == target }
                ?: throw Exception("Product not found in USDA")
        }
    }

    /** [dataTypes] = null searches every dataset; encoded "Survey (FNDDS)" filters were rejected with HTTP 400. */
    private suspend fun request(query: String, page: Int, pageSize: Int, dataTypes: String?): Result<JSONObject> =
        withContext(Dispatchers.IO) {
            if (System.currentTimeMillis() < rateLimitedUntil) return@withContext Result.failure(rateLimitError())
            try {
                val url = "$BASE_URL/foods/search?api_key=${encode(apiKey())}&query=${encode(query)}" +
                    (dataTypes?.let { "&dataType=${encode(it)}" } ?: "") + "&pageSize=$pageSize&pageNumber=$page"
                val connection = (URL(url).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = TIMEOUT_MS
                    readTimeout = TIMEOUT_MS
                }
                try {
                    when (val code = connection.responseCode) {
                        HttpURLConnection.HTTP_OK ->
                            Result.success(JSONObject(connection.inputStream.bufferedReader().use { it.readText() }))
                        429 -> {
                            rateLimitedUntil = System.currentTimeMillis() + RATE_LIMIT_BACKOFF_MS
                            Result.failure(rateLimitError())
                        }
                        HttpURLConnection.HTTP_FORBIDDEN -> Result.failure(Exception("USDA API key was rejected; check it in Meal Logger settings"))
                        else -> Result.failure(Exception("USDA HTTP $code"))
                    }
                } finally {
                    connection.disconnect()
                }
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    private fun rateLimitError() = Exception(
        if (isUsingDemoKey()) "USDA hourly limit reached; add a free USDA API key in Meal Logger settings"
        else "USDA rate limit reached; try again later"
    )

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
}
