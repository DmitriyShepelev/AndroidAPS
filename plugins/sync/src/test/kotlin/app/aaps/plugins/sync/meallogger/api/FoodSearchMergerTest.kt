package app.aaps.plugins.sync.meallogger.api

import app.aaps.plugins.sync.meallogger.models.FoodDataSource
import app.aaps.plugins.sync.meallogger.models.FoodProduct
import app.aaps.plugins.sync.meallogger.models.FoodSearchResult
import app.aaps.plugins.sync.meallogger.models.NutritionData
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FoodSearchMergerTest {

    private fun food(
        name: String,
        source: FoodDataSource,
        barcode: String = "${source.name}_$name",
        brand: String? = null,
        per100g: NutritionData = NutritionData(calories = 100.0, carbohydrate = 10.0, protein = 5.0, totalFat = 4.0),
        servingGrams: Double? = null,
        servingLabel: String? = null,
        imageUrl: String? = null
    ): FoodProduct {
        val nutrition = servingGrams?.let { grams ->
            per100g.copy(
                calories = per100g.calories * grams / 100,
                carbohydrate = per100g.carbohydrate * grams / 100,
                protein = per100g.protein * grams / 100,
                totalFat = per100g.totalFat * grams / 100,
                fiber = per100g.fiber?.times(grams / 100)
            )
        } ?: per100g
        return FoodProduct(
            barcode = barcode,
            name = name,
            brand = brand,
            imageUrl = imageUrl,
            servingSize = servingLabel ?: if (servingGrams == null) "100 g" else "$servingGrams g",
            servingSizeGrams = servingGrams ?: 100.0,
            nutrition = nutrition,
            nutritionPer100g = per100g,
            isNutritionPer100g = servingGrams == null,
            dataSource = source
        )
    }

    @Test
    fun sameBarcodeAcrossSourcesMergesIntoLabelRecordWithMissingFieldsFilled() {
        val usda = food(
            "Dave's Killer Bread, 21 Whole Grains And Seeds", FoodDataSource.USDA_BRANDED, barcode = "013764027053",
            brand = "Dave's Killer Bread", per100g = NutritionData(267.0, 48.9, 11.1, 4.44), servingGrams = 45.0,
            servingLabel = "1 slice (45 g)"
        )
        val off = food(
            "Organic Bread 21 Whole Grains and Seeds", FoodDataSource.OPEN_FOOD_FACTS, barcode = "0013764027053",
            brand = "Dave's Killer Bread", per100g = NutritionData(244.0, 48.9, 13.3, 4.4, fiber = 11.1, sodium = 378.0),
            imageUrl = "https://example.invalid/daves.jpg"
        )

        val merged = FoodSearchMerger.mergeAndRank("daves killer bread", listOf(off, usda))

        assertEquals(1, merged.size)
        val result = merged.single()
        assertEquals(FoodDataSource.USDA_BRANDED, result.dataSource)
        assertEquals(267.0, result.nutritionPer100g!!.calories, 0.001)
        assertEquals(11.1, result.nutritionPer100g!!.fiber!!, 0.001)
        assertEquals(11.1 * 0.45, result.nutrition.fiber!!, 0.001)
        assertEquals("https://example.invalid/daves.jpg", result.imageUrl)
    }

    @Test
    fun plainFoodOutranksPackagedDishesForGenericQuery() {
        val results = FoodSearchMerger.mergeAndRank(
            "broccoli",
            listOf(
                food("Broccoli Cheddar Soup", FoodDataSource.OPEN_FOOD_FACTS, barcode = "0077958790918", brand = "Panera Bread"),
                food("Bowls Broccoli & Cheddar Bake", FoodDataSource.OPEN_FOOD_FACTS, barcode = "0042272008117", brand = "Amy's"),
                food("Broccoli, raw", FoodDataSource.USDA_FOUNDATION, per100g = NutritionData(34.0, 6.6, 2.8, 0.4, fiber = 2.6))
            )
        )

        assertEquals("Broccoli, raw", results.first().name)
    }

    @Test
    fun usdaPlainFoodRepeatedAcrossDatasetsCollapsesToFoundation() {
        val results = FoodSearchMerger.mergeAndRank(
            "broccoli",
            listOf(
                food("Broccoli, raw", FoodDataSource.USDA_SURVEY, per100g = NutritionData(39.0, 6.3, 2.6, 0.3)),
                food("Broccoli, raw", FoodDataSource.USDA_SR_LEGACY, per100g = NutritionData(34.0, 6.6, 2.8, 0.4)),
                food("Broccoli, raw", FoodDataSource.USDA_FOUNDATION, per100g = NutritionData(31.0, 6.3, 2.6, 0.3))
            )
        )

        assertEquals(1, results.size)
        assertEquals(FoodDataSource.USDA_FOUNDATION, results.single().dataSource)
    }

    @Test
    fun plainPreparationOutranksBreadedUnlessRequested() {
        val breaded = food("Chicken breast tenders, breaded, cooked, microwaved", FoodDataSource.USDA_SR_LEGACY)
        val roasted = food("Chicken, broilers or fryers, breast, meat only, cooked, roasted", FoodDataSource.USDA_SR_LEGACY)

        assertEquals(roasted.name, FoodSearchMerger.mergeAndRank("chicken breast cooked", listOf(breaded, roasted)).first().name)
        assertEquals(breaded.name, FoodSearchMerger.mergeAndRank("breaded chicken breast", listOf(breaded, roasted)).first().name)
    }

    @Test
    fun namedBrandOutranksGenericFood() {
        val results = FoodSearchMerger.mergeAndRank(
            "daves killer bread",
            listOf(
                food("Bread, whole-wheat, commercially prepared", FoodDataSource.USDA_SR_LEGACY),
                food("21 Whole Grains and Seeds", FoodDataSource.OPEN_FOOD_FACTS, barcode = "0013764027756", brand = "Dave's Killer Bread")
            )
        )

        assertEquals("21 Whole Grains and Seeds", results.first().name)
    }

    @Test
    fun savedFoodRanksFirstAndWordsMayBeReordered() {
        val results = FoodSearchMerger.mergeAndRank(
            "breast chicken",
            listOf(
                food("Chicken, broilers or fryers, breast, meat only, cooked, roasted", FoodDataSource.USDA_SR_LEGACY),
                food("Chicken breast tenderloins cooked", FoodDataSource.MY_FOODS, barcode = "custom_1")
            )
        )

        assertEquals(FoodDataSource.MY_FOODS, results.first().dataSource)
    }

    @Test
    fun savedFoodsWithSameNameButDifferentIdsStaySeparate() {
        val results = FoodSearchMerger.mergeAndRank(
            "shake",
            listOf(
                food("Shake", FoodDataSource.MY_FOODS, barcode = "custom_carb", per100g = NutritionData(100.0, 25.0, 0.0, 0.0)),
                food("Shake", FoodDataSource.MY_FOODS, barcode = "custom_protein", per100g = NutritionData(100.0, 0.0, 25.0, 0.0))
            )
        )

        assertEquals(2, results.size)
    }

    @Test
    fun mergingLiquidLabelsNeverInventsGramWeight() {
        val usdaLiquid = food("Maple Syrup", FoodDataSource.USDA_BRANDED, barcode = "012345678905").copy(
            servingSize = "1 tbsp (15 ml)", servingSizeGrams = null, nutritionPer100g = null, isNutritionPer100g = false
        )
        val offLiquid = food("Maple Syrup", FoodDataSource.OPEN_FOOD_FACTS, barcode = "0012345678905").copy(
            servingSize = "1 tbsp (15 ml)", servingSizeGrams = null, nutritionPer100g = null, isNutritionPer100g = false,
            imageUrl = "https://example.invalid/syrup.jpg"
        )

        val merged = FoodSearchMerger.mergeBarcodeResults("012345678905", listOf(offLiquid, usdaLiquid))!!

        assertEquals(null, merged.servingSizeGrams)
        assertEquals(null, merged.nutritionPer100g)
        assertEquals("https://example.invalid/syrup.jpg", merged.imageUrl)
    }

    @Test
    fun entriesWithoutNutritionAreDropped() {
        val empty = food("Mystery item", FoodDataSource.OPEN_FOOD_FACTS, barcode = "0000000000017", per100g = NutritionData())
        assertTrue(FoodSearchMerger.mergeAndRank("mystery", listOf(empty)).isEmpty())
    }

    @Test
    fun barcodeKeyNormalizesUpcAndEan() {
        assertEquals(FoodSearchMerger.gtinKey("013764027053"), FoodSearchMerger.gtinKey("0013764027053"))
        assertEquals(null, FoodSearchMerger.gtinKey("usda_12345"))
        assertNotNull(FoodSearchMerger.mergeBarcodeResults("0013764027053", listOf(food("x", FoodDataSource.USDA_BRANDED, barcode = "013764027053"))))
    }

    @Test
    fun failedSourcesBecomeWarningsUnlessEverySourceFails() {
        val ok = FoodSearchResult(listOf(food("Apple, raw", FoodDataSource.USDA_SR_LEGACY)), 1, 1, 50)
        val partial = FoodDatabaseProvider.combineSearch(
            "apple", 1, 50,
            listOf(
                FoodDatabaseProvider.Companion.SourceOutcome("USDA FoodData Central", Result.success(ok)),
                FoodDatabaseProvider.Companion.SourceOutcome("Open Food Facts", Result.failure(Exception("timed out")))
            )
        ).getOrThrow()
        assertEquals(1, partial.products.size)
        assertEquals(listOf("Open Food Facts: timed out"), partial.warnings)

        val failed = FoodDatabaseProvider.combineSearch(
            "apple", 1, 50,
            listOf(FoodDatabaseProvider.Companion.SourceOutcome("Open Food Facts", Result.failure<FoodSearchResult>(Exception("HTTP 503"))))
        )
        assertTrue(failed.isFailure)
    }
}
