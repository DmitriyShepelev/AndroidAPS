package app.aaps.plugins.sync.meallogger.api

import app.aaps.plugins.sync.meallogger.models.FoodDataSource
import app.aaps.plugins.sync.meallogger.models.FoodProduct
import app.aaps.plugins.sync.meallogger.models.NutritionData
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min

/**
 * Combines results from several food databases into one deduplicated, relevance-ranked list.
 */
internal object FoodSearchMerger {

    private val STOP_WORDS = setOf("a", "an", "and", "the", "of", "with", "in", "for", "or")
    private val ADDED_INGREDIENT_WORDS = setOf(
        "breaded", "battered", "fried", "sauce", "gravy", "glazed", "candied", "sweetened", "frosted", "creamed", "honey", "syrup"
    )

    /** Normalizes UPC-A, EAN-8/13, and GTIN-14 codes so the same product matches across databases. */
    fun gtinKey(barcode: String?): String? {
        if (barcode.isNullOrBlank() || !barcode.all(Char::isDigit) || barcode.length !in 8..14) return null
        return barcode.padStart(14, '0')
    }

    fun mergeAndRank(query: String, products: List<FoodProduct>): List<FoodProduct> {
        val queryTokens = tokens(query).distinct()
        return dedupe(products)
            .map { it to score(queryTokens, it) }
            .sortedWith(compareByDescending<Pair<FoodProduct, Double>> { it.second }.thenBy { priority(it.first.dataSource) })
            .map { it.first }
    }

    /** Picks the most authoritative barcode match and fills fields it lacks from the others. */
    fun mergeBarcodeResults(barcode: String, products: List<FoodProduct>): FoodProduct? {
        val target = gtinKey(barcode)
        val matching = products.filter { target == null || gtinKey(it.barcode) == null || gtinKey(it.barcode) == target }
        return matching.takeIf { it.isNotEmpty() }?.let(::mergeCluster)
    }

    fun dedupe(products: List<FoodProduct>): List<FoodProduct> {
        val clusters = LinkedHashMap<String, MutableList<FoodProduct>>()
        products.filter(::hasNutrition).forEach { product ->
            clusters.getOrPut(clusterKey(product)) { mutableListOf() }.add(product)
        }
        return clusters.values.map(::mergeCluster)
    }

    private fun clusterKey(product: FoodProduct): String {
        gtinKey(product.barcode)?.let { return "gtin:$it" }
        // USDA repeats plain foods across Foundation, SR Legacy, and FNDDS; keep the most authoritative one.
        if (product.dataSource?.isGeneric == true) return "generic:${tokens(product.name).joinToString(" ")}"
        return "id:${product.dataSource}:${product.barcode}"
    }

    private fun mergeCluster(cluster: List<FoodProduct>): FoodProduct {
        val ordered = cluster.sortedWith(compareBy<FoodProduct> { priority(it.dataSource) }.thenByDescending(::completeness))
        if (ordered.first().dataSource?.isGeneric == true) return ordered.first()
        var merged = ordered.first()
        for (other in ordered.drop(1)) merged = fillFrom(merged, other)
        return merged
    }

    private fun fillFrom(primary: FoodProduct, other: FoodProduct): FoodProduct {
        // A per-serving record with no weight (e.g. a liquid label in mL) has no gram basis to borrow.
        val volumeOnly = !primary.isNutritionPer100g && primary.nutritionPer100g == null && primary.servingSizeGrams == null
        val per100g = when {
            volumeOnly -> null
            primary.nutritionPer100g == null -> other.nutritionPer100g
            other.nutritionPer100g == null -> primary.nutritionPer100g
            else -> fillNutrients(primary.nutritionPer100g, other.nutritionPer100g)
        }
        var result = primary.copy(
            brand = primary.brand ?: other.brand,
            imageUrl = primary.imageUrl ?: other.imageUrl,
            nutritionPer100g = per100g,
            ingredients = primary.ingredients ?: other.ingredients,
            allergens = primary.allergens ?: other.allergens,
            nutriScore = primary.nutriScore ?: other.nutriScore
        )
        if (per100g != null) {
            val primaryGrams = primary.servingSizeGrams?.takeIf { it > 0 }
            result = when {
                primary.isNutritionPer100g -> result.copy(nutrition = fillNutrients(primary.nutrition, per100g))
                primaryGrams != null -> result.copy(nutrition = fillNutrients(primary.nutrition, scale(per100g, primaryGrams / 100.0)))
                else -> result
            }
        }
        if (result.isNutritionPer100g && !other.isNutritionPer100g && per100g != null) {
            val grams = other.servingSizeGrams?.takeIf { it > 0 }
            if (grams != null) {
                result = result.copy(
                    servingSize = other.servingSize,
                    servingSizeGrams = grams,
                    nutrition = scale(per100g, grams / 100.0),
                    isNutritionPer100g = false
                )
            }
        }
        return result
    }

    private fun fillNutrients(primary: NutritionData, other: NutritionData) = primary.copy(
        fiber = primary.fiber ?: other.fiber,
        sugar = primary.sugar ?: other.sugar,
        sugarAlcohols = primary.sugarAlcohols ?: other.sugarAlcohols,
        sodium = primary.sodium ?: other.sodium,
        saturatedFat = primary.saturatedFat ?: other.saturatedFat,
        transFat = primary.transFat ?: other.transFat,
        cholesterol = primary.cholesterol ?: other.cholesterol,
        potassium = primary.potassium ?: other.potassium,
        vitaminA = primary.vitaminA ?: other.vitaminA,
        vitaminC = primary.vitaminC ?: other.vitaminC,
        calcium = primary.calcium ?: other.calcium,
        iron = primary.iron ?: other.iron
    )

    internal fun scale(n: NutritionData, factor: Double) = n.copy(
        calories = n.calories * factor,
        carbohydrate = n.carbohydrate * factor,
        protein = n.protein * factor,
        totalFat = n.totalFat * factor,
        fiber = n.fiber?.times(factor),
        sugar = n.sugar?.times(factor),
        sugarAlcohols = n.sugarAlcohols?.times(factor),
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

    /** Lower is more authoritative: your own foods, then manufacturer labels, lab data, and crowd data. */
    private fun priority(source: FoodDataSource?): Int = when (source) {
        FoodDataSource.MY_FOODS -> 0
        FoodDataSource.USDA_BRANDED -> 1
        FoodDataSource.USDA_FOUNDATION -> 2
        FoodDataSource.USDA_SR_LEGACY -> 3
        FoodDataSource.USDA_SURVEY -> 4
        FoodDataSource.FATSECRET -> 5
        FoodDataSource.OPEN_FOOD_FACTS -> 6
        null -> 7
    }

    private fun hasNutrition(product: FoodProduct): Boolean {
        val n = product.nutritionPer100g ?: product.nutrition
        return n.calories > 0 || n.carbohydrate > 0 || n.protein > 0 || n.totalFat > 0
    }

    private fun completeness(product: FoodProduct): Int {
        val n = product.nutritionPer100g ?: product.nutrition
        return listOf(
            n.fiber != null, n.sugar != null, n.sodium != null, product.servingSizeGrams != null,
            product.nutritionPer100g != null, product.imageUrl != null
        ).count { it }
    }

    internal fun score(queryTokens: List<String>, product: FoodProduct): Double {
        if (queryTokens.isEmpty()) return 0.0
        val nameTokens = tokens(product.name)
        val brandTokens = tokens(product.brand.orEmpty()).toSet()
        val allTokens = nameTokens.toSet() + brandTokens
        fun matches(query: String, candidates: Set<String>) =
            candidates.any { it == query || (query.length >= 4 && it.startsWith(query)) }

        val matched = queryTokens.count { matches(it, allTokens) }
        var score = 100.0 * matched / queryTokens.size
        if (matched == 0) score -= 50.0

        val nameText = nameTokens.joinToString(" ")
        if (nameText.startsWith(queryTokens.first())) score += 5.0
        if (queryTokens.size > 1 && nameText.contains(queryTokens.joinToString(" "))) score += 10.0

        val extraWords = nameTokens.distinct().count { token -> queryTokens.none { it == token || (it.length >= 4 && token.startsWith(it)) } }
        score -= min(extraWords, 12) * 2.0
        // Coatings and sauces change carbs substantially; rank them below plain versions unless requested.
        score -= nameTokens.distinct().count { it in ADDED_INGREDIENT_WORDS && it !in queryTokens } * 6.0

        val brandMatched = queryTokens.any { matches(it, brandTokens) }
        when {
            product.dataSource == FoodDataSource.MY_FOODS -> score += 25.0
            product.dataSource?.isGeneric == true && !brandMatched -> score += 8.0
            brandMatched -> score += 12.0
        }

        val n = product.nutritionPer100g ?: product.nutrition
        if (n.fiber != null) score += 2.0
        if (product.servingSizeGrams != null) score += 2.0
        if (n.calories > 0 && n.carbohydrate + n.protein + n.totalFat > 0) {
            // Penalize entries whose macros cannot plausibly produce their calories.
            val estimated = 4 * n.carbohydrate + 4 * n.protein + 9 * n.totalFat
            if (abs(estimated - n.calories) > n.calories * 0.5 + 20) score -= 10.0
        }
        return score
    }

    internal fun tokens(text: String): List<String> =
        text.lowercase(Locale.US)
            .replace("'", "").replace("\u2019", "")
            .split(Regex("[^\\p{L}\\p{N}]+"))
            .filter { it.isNotEmpty() && it !in STOP_WORDS }
            .map(::stem)

    private fun stem(word: String): String = when {
        word.length > 4 && word.endsWith("ies") -> word.dropLast(3) + "y"
        word.length > 4 && (word.endsWith("ches") || word.endsWith("shes") || word.endsWith("xes") || word.endsWith("oes")) -> word.dropLast(2)
        word.length > 3 && word.endsWith("s") && !word.endsWith("ss") -> word.dropLast(1)
        else -> word
    }
}
