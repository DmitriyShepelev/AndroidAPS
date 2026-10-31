package app.aaps.plugins.sync.meallogger.api

import app.aaps.plugins.sync.meallogger.models.FoodDataSource
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class UsdaFoodDataCentralApiTest {

    private fun nutrient(number: String, value: Double, unit: String) =
        """{"nutrientNumber":"$number","value":$value,"unitName":"$unit"}"""

    @Test
    fun brandedFoodUsesLabelServingAndUpc() {
        val json = JSONObject(
            """{"foods":[{"fdcId":2674263,"dataType":"Branded",
            "description":"DAVE'S KILLER BREAD, 21 WHOLE GRAINS AND SEEDS ORGANIC BREAD",
            "brandOwner":"Avb Corp.","brandName":"DAVE'S KILLER BREAD","gtinUpc":"013764027053",
            "servingSize":45.0,"servingSizeUnit":"GRM","householdServingFullText":"1 SLICE",
            "foodNutrients":[${nutrient("208", 267.0, "KCAL")},${nutrient("205", 48.9, "G")},
            ${nutrient("203", 11.1, "G")},${nutrient("204", 4.44, "G")},${nutrient("291", 11.1, "G")},
            ${nutrient("307", 400.0, "MG")}]}]}"""
        )

        val food = UsdaFoodDataCentralApi.parseSearchResponse(json).single()

        assertEquals("013764027053", food.barcode)
        assertEquals("Dave's Killer Bread, 21 Whole Grains And Seeds Organic Bread", food.name)
        assertEquals("Dave's Killer Bread", food.brand)
        assertEquals("1 slice (45 g)", food.servingSize)
        assertFalse(food.isNutritionPer100g)
        assertEquals(120.15, food.nutrition.calories, 0.001)
        assertEquals(22.005, food.nutrition.carbohydrate, 0.001)
        assertEquals(4.995, food.nutrition.fiber!!, 0.001)
        assertEquals(267.0, food.nutritionPer100g!!.calories, 0.001)
        assertEquals(FoodDataSource.USDA_BRANDED, food.dataSource)
    }

    @Test
    fun foundationFoodFallsBackToAtwaterEnergyAndPer100g() {
        val json = JSONObject(
            """{"foods":[{"fdcId":747447,"dataType":"Foundation","description":"Broccoli, raw",
            "foodNutrients":[${nutrient("957", 39.0, "KCAL")},${nutrient("205", 6.27, "G")},
            ${nutrient("203", 2.57, "G")},${nutrient("204", 0.34, "G")},${nutrient("291", 2.4, "G")}]}]}"""
        )

        val food = UsdaFoodDataCentralApi.parseSearchResponse(json).single()

        assertEquals("usda_747447", food.barcode)
        assertEquals("Broccoli, raw", food.name)
        assertTrue(food.isNutritionPer100g)
        assertEquals(100.0, food.servingSizeGrams!!, 0.0)
        assertEquals(39.0, food.nutrition.calories, 0.001)
        assertEquals(FoodDataSource.USDA_FOUNDATION, food.dataSource)
    }

    @Test
    fun unsupportedOrIncompleteRecordsAreSkipped() {
        val json = JSONObject(
            """{"foods":[{"fdcId":1,"dataType":"Experimental","description":"x","foodNutrients":[${nutrient("208", 1.0, "KCAL")}]},
            {"fdcId":2,"dataType":"SR Legacy","description":"No nutrients","foodNutrients":[]},
            {"fdcId":3,"dataType":"Branded","description":"NO CARBS LISTED","foodNutrients":[${nutrient("208", 50.0, "KCAL")},
            ${nutrient("203", 5.0, "G")},${nutrient("204", 2.0, "G")}]}]}"""
        )
        assertTrue(UsdaFoodDataCentralApi.parseSearchResponse(json).isEmpty())
    }

    @Test
    fun brandedLiquidHasNoGramBasis() {
        val json = JSONObject(
            """{"foods":[{"fdcId":4,"dataType":"Branded","description":"MAPLE SYRUP","gtinUpc":"012345678905",
            "servingSize":15.0,"servingSizeUnit":"MLT","householdServingFullText":"1 Tbsp",
            "foodNutrients":[${nutrient("208", 260.0, "KCAL")},${nutrient("205", 67.0, "G")},
            ${nutrient("203", 0.0, "G")},${nutrient("204", 0.0, "G")}]}]}"""
        )

        val food = UsdaFoodDataCentralApi.parseSearchResponse(json).single()

        assertEquals("1 tbsp (15 ml)", food.servingSize)
        assertEquals(null, food.servingSizeGrams)
        assertEquals(null, food.nutritionPer100g)
        assertEquals(10.05, food.nutrition.carbohydrate, 0.001)
    }

    @Test
    fun scannedEan13WithLeadingZeroQueriesUsdaUpc() {
        assertEquals("013764027053", UsdaFoodDataCentralApi.barcodeQuery("0013764027053"))
        assertEquals("4006381333931", UsdaFoodDataCentralApi.barcodeQuery("4006381333931"))
    }
}
