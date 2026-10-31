package app.aaps.plugins.sync.meallogger.models

import java.util.UUID

/**
 * Represents a manually recorded insulin entry associated with a meal.
 * These entries are record-only and do NOT factor into closed loop logic.
 */
data class InsulinEntry(
    val id: String = UUID.randomUUID().toString(),
    val insulinType: String,           // 'Regular Insulin', 'Lyumjev', 'Novolog', etc.
    val units: Double,                 // Insulin units
    val timeOffsetMinutes: Int = 0,    // Offset from meal time (-45 to 0, negative = before meal)
    val timestamp: Long = System.currentTimeMillis(),  // Actual injection time
    val isManualRecord: Boolean = true // Always true - does not affect closed loop
)

/**
 * Represents a meal entry logged by the user with full nutrition data
 */
data class MealEntry(
    val id: String = UUID.randomUUID().toString(),
    val timestamp: Long = System.currentTimeMillis(),
    val name: String,
    val barcode: String? = null,
    val servingSize: Double = 1.0,
    val servingUnit: String = "serving",
    val nutrition: NutritionData,
    val notes: String? = null,
    val source: MealSource = MealSource.MANUAL,
    val uploadedToNightscout: Boolean = false,
    // Optional: for composed-meal favorites/editing
    val components: List<MealComponent>? = null,
    // Optional: manually recorded insulin entries associated with this meal
    val insulinEntries: List<InsulinEntry>? = null
) {
    /**
     * Returns adjusted nutrition values based on serving size
     */
    fun getAdjustedNutrition(): NutritionData {
        return nutrition.copy(
            calories = nutrition.calories * servingSize,
            carbohydrate = nutrition.carbohydrate * servingSize,
            protein = nutrition.protein * servingSize,
            totalFat = nutrition.totalFat * servingSize,
            fiber = (nutrition.fiber ?: 0.0) * servingSize,
            sugar = (nutrition.sugar ?: 0.0) * servingSize,
            sodium = (nutrition.sodium ?: 0.0) * servingSize,
            saturatedFat = (nutrition.saturatedFat ?: 0.0) * servingSize,
            transFat = (nutrition.transFat ?: 0.0) * servingSize,
            cholesterol = (nutrition.cholesterol ?: 0.0) * servingSize,
            potassium = (nutrition.potassium ?: 0.0) * servingSize,
            vitaminA = (nutrition.vitaminA ?: 0.0) * servingSize,
            vitaminC = (nutrition.vitaminC ?: 0.0) * servingSize,
            calcium = (nutrition.calcium ?: 0.0) * servingSize,
            iron = (nutrition.iron ?: 0.0) * servingSize
        )
    }
}

/**
 * Nutrition data for a food item per serving
 */
data class NutritionData(
    val calories: Double = 0.0,           // kcal
    val carbohydrate: Double = 0.0,       // grams
    val protein: Double = 0.0,            // grams
    val totalFat: Double = 0.0,           // grams
    val fiber: Double? = null,            // grams
    val sugar: Double? = null,            // grams
    val sugarAlcohols: Double? = null,    // grams (for net carbs calculation)
    val sodium: Double? = null,           // mg
    val saturatedFat: Double? = null,     // grams
    val transFat: Double? = null,         // grams
    val monosaturatedFat: Double? = null, // grams
    val polysaturatedFat: Double? = null, // grams
    val cholesterol: Double? = null,      // mg
    val potassium: Double? = null,        // mg
    val vitaminA: Double? = null,         // mcg or IU
    val vitaminC: Double? = null,         // mg
    val calcium: Double? = null,          // mg
    val iron: Double? = null              // mg
) {
    /**
     * Calculate net carbs for insulin dosing
     * Net Carbs = Total Carbs - Fiber - Sugar Alcohols
     */
    fun getNetCarbs(): Double {
        return carbohydrate - (fiber ?: 0.0) - (sugarAlcohols ?: 0.0)
    }
}

/**
 * Source of the meal entry
 */
enum class MealSource {
    MANUAL,          // Manually entered by user
    BARCODE_SCAN,    // Scanned from barcode
    SEARCH,          // Found via food database search
    RECENT,          // Selected from recent meals
    FAVORITE,        // Selected from favorites
    COMPOSED         // Composed from multiple foods
}

/**
 * Food item returned from Open Food Facts API
 */
data class FoodProduct(
    val barcode: String,
    val name: String,
    val brand: String? = null,
    val imageUrl: String? = null,
    val servingSize: String? = null,
    val servingSizeGrams: Double? = null,
    val nutrition: NutritionData,
    val nutritionPer100g: NutritionData? = null,  // Always store per-100g values for gram calculations
    val isNutritionPer100g: Boolean = false,       // True if nutrition field is per 100g, false if per serving
    val ingredients: String? = null,
    val allergens: String? = null,
    val nutriScore: String? = null,
    val dataSource: FoodDataSource? = null
)

/**
 * Where a food's nutrition came from. Generic sources describe a plain food rather than a packaged product.
 */
enum class FoodDataSource(val label: String, val isGeneric: Boolean) {
    MY_FOODS("My foods", false),
    USDA_FOUNDATION("USDA", true),
    USDA_SR_LEGACY("USDA", true),
    USDA_SURVEY("USDA", true),
    USDA_BRANDED("USDA label", false),
    OPEN_FOOD_FACTS("Open Food Facts", false),
    FATSECRET("FatSecret", false)
}

/**
 * Insulin dose calculation result
 */
data class InsulinDoseResult(
    val mealEntry: MealEntry,
    val netCarbs: Double,
    val protein: Double,
    val carbsRegular: Double,    // Carb portion using regular insulin
    val carbsRapid: Double,      // Carb portion using rapid insulin
    val proteinRegular: Double,  // Protein portion (always regular)
    val totalRegularDose: Double,  // Option A: All regular
    val totalRapidDose: Double,    // Option B: Rapid portion
    // Correction dose fields
    val currentBgMgdl: Double? = null,      // Current blood glucose in mg/dL
    val targetBgMgdl: Double? = null,       // Target blood glucose in mg/dL
    val isfMgdl: Double? = null,            // Insulin Sensitivity Factor in mg/dL per unit
    val correctionDose: Double? = null,     // Correction dose (can be negative if below target)
    val activityAdjustmentNote: String? = null
) {
    /**
     * Option A: All Regular Insulin
     */
    fun getOptionADose(): Double = carbsRegular + proteinRegular
    
    /**
     * Option B: Rapid + Regular
     * Returns Pair(rapidDose, regularDose)
     */
    fun getOptionBDose(): Pair<Double, Double> = Pair(carbsRapid, proteinRegular)
    
    /**
     * Option A with correction: All Regular + correction
     */
    fun getOptionAWithCorrection(): Double = getOptionADose() + (correctionDose ?: 0.0)
    
    /**
     * Option B with correction: Rapid portion includes correction, Regular stays the same
     * Returns Pair(rapidDose + correction, regularDose)
     */
    fun getOptionBWithCorrection(): Pair<Double, Double> = Pair(carbsRapid + (correctionDose ?: 0.0), proteinRegular)
    
    /**
     * Check if current BG data is available for correction calculation
     */
    fun hasCorrectionData(): Boolean = currentBgMgdl != null && targetBgMgdl != null && isfMgdl != null
}

/**
 * Food search result with pagination
 */
data class FoodSearchResult(
    val products: List<FoodProduct>,
    val totalCount: Int,
    val page: Int,
    val pageSize: Int,
    val warnings: List<String> = emptyList()
)

/**
 * Represents a single food item within a composed meal
 */
data class MealComponent(
    val foodProduct: FoodProduct? = null,  // If from search/barcode
    val mealEntry: MealEntry? = null,     // If from saved meal
    val name: String,                      // Display name
    val quantity: Double = 1.0,           // Quantity (servings or grams)
    val quantityUnit: String = "serving",  // "serving" or "g" (grams)
    val nutrition: NutritionData          // Nutrition for this quantity
) {
    /**
     * Get the total nutrition for this component
     */
    fun getTotalNutrition(): NutritionData {
        return nutrition.copy(
            calories = nutrition.calories * quantity,
            carbohydrate = nutrition.carbohydrate * quantity,
            protein = nutrition.protein * quantity,
            totalFat = nutrition.totalFat * quantity,
            fiber = (nutrition.fiber ?: 0.0) * quantity,
            sugar = (nutrition.sugar ?: 0.0) * quantity,
            sugarAlcohols = (nutrition.sugarAlcohols ?: 0.0) * quantity,
            sodium = (nutrition.sodium ?: 0.0) * quantity,
            saturatedFat = (nutrition.saturatedFat ?: 0.0) * quantity,
            transFat = (nutrition.transFat ?: 0.0) * quantity,
            monosaturatedFat = (nutrition.monosaturatedFat ?: 0.0) * quantity,
            polysaturatedFat = (nutrition.polysaturatedFat ?: 0.0) * quantity,
            cholesterol = (nutrition.cholesterol ?: 0.0) * quantity,
            potassium = (nutrition.potassium ?: 0.0) * quantity,
            vitaminA = (nutrition.vitaminA ?: 0.0) * quantity,
            vitaminC = (nutrition.vitaminC ?: 0.0) * quantity,
            calcium = (nutrition.calcium ?: 0.0) * quantity,
            iron = (nutrition.iron ?: 0.0) * quantity
        )
    }
}

/**
 * Represents a composed meal made from multiple food items
 */
data class MealComposition(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val components: List<MealComponent>,
    val timestamp: Long = System.currentTimeMillis(),
    val notes: String? = null
) {
    /**
     * Calculate total nutrition for the entire composed meal
     */
    fun getTotalNutrition(): NutritionData {
        if (components.isEmpty()) {
            return NutritionData()
        }
        
        return components.fold(NutritionData()) { acc, component ->
            val componentNutrition = component.getTotalNutrition()
            combineNutrition(acc, componentNutrition)
        }
    }
    
    /**
     * Convert to MealEntry for logging
     */
    fun toMealEntry(): MealEntry {
        return MealEntry(
            id = id,
            name = name,
            nutrition = getTotalNutrition(),
            notes = notes,
            source = MealSource.COMPOSED,
            servingSize = 1.0,
            servingUnit = "meal",
            components = components
        )
    }
}

/**
 * Helper function to combine two NutritionData objects
 */
fun combineNutrition(nutrition1: NutritionData, nutrition2: NutritionData): NutritionData {
    return NutritionData(
        calories = nutrition1.calories + nutrition2.calories,
        carbohydrate = nutrition1.carbohydrate + nutrition2.carbohydrate,
        protein = nutrition1.protein + nutrition2.protein,
        totalFat = nutrition1.totalFat + nutrition2.totalFat,
        fiber = (nutrition1.fiber ?: 0.0) + (nutrition2.fiber ?: 0.0),
        sugar = (nutrition1.sugar ?: 0.0) + (nutrition2.sugar ?: 0.0),
        sugarAlcohols = (nutrition1.sugarAlcohols ?: 0.0) + (nutrition2.sugarAlcohols ?: 0.0),
        sodium = (nutrition1.sodium ?: 0.0) + (nutrition2.sodium ?: 0.0),
        saturatedFat = (nutrition1.saturatedFat ?: 0.0) + (nutrition2.saturatedFat ?: 0.0),
        transFat = (nutrition1.transFat ?: 0.0) + (nutrition2.transFat ?: 0.0),
        monosaturatedFat = (nutrition1.monosaturatedFat ?: 0.0) + (nutrition2.monosaturatedFat ?: 0.0),
        polysaturatedFat = (nutrition1.polysaturatedFat ?: 0.0) + (nutrition2.polysaturatedFat ?: 0.0),
        cholesterol = (nutrition1.cholesterol ?: 0.0) + (nutrition2.cholesterol ?: 0.0),
        potassium = (nutrition1.potassium ?: 0.0) + (nutrition2.potassium ?: 0.0),
        vitaminA = (nutrition1.vitaminA ?: 0.0) + (nutrition2.vitaminA ?: 0.0),
        vitaminC = (nutrition1.vitaminC ?: 0.0) + (nutrition2.vitaminC ?: 0.0),
        calcium = (nutrition1.calcium ?: 0.0) + (nutrition2.calcium ?: 0.0),
        iron = (nutrition1.iron ?: 0.0) + (nutrition2.iron ?: 0.0)
    )
}
