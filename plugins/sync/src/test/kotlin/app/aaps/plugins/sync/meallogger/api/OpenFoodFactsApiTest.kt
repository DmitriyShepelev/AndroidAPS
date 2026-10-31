package app.aaps.plugins.sync.meallogger.api

import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class OpenFoodFactsApiTest {

    private val api = OpenFoodFactsApi()

    private fun product(extra: String, nutriments: String) =
        JSONObject("""{"code":"0012345678905","product_name":"Test food",$extra"nutriments":{$nutriments}}""")

    @Test
    fun incompleteServingBasisFallsBackToScaledPer100g() {
        val food = api.parseProduct(
            product(
                """"serving_size":"1 bar (30 g)","serving_quantity":30,"serving_quantity_unit":"g",""",
                """"energy-kcal_100g":400,"carbohydrates_100g":40,"proteins_100g":20,"fat_100g":18,"energy-kcal_serving":120"""
            )
        )!!

        assertFalse(food.isNutritionPer100g)
        assertEquals(30.0, food.servingSizeGrams!!, 0.0)
        assertEquals(12.0, food.nutrition.carbohydrate, 0.001)
    }

    @Test
    fun servingOnlyDataHasNoInventedPer100g() {
        val food = api.parseProduct(
            product(
                """"serving_size":"1 slice (45 g)",""",
                """"energy-kcal_serving":110,"carbohydrates_serving":22,"proteins_serving":6,"fat_serving":2"""
            )
        )!!

        assertNull(food.nutritionPer100g)
        assertEquals(45.0, food.servingSizeGrams!!, 0.0)
        assertEquals(22.0, food.nutrition.carbohydrate, 0.0)
    }

    @Test
    fun liquidServingHasNoGramWeight() {
        val food = api.parseProduct(
            product(
                """"serving_size":"1 portion (30 ml)","serving_quantity":30,"serving_quantity_unit":"ml",""",
                """"energy-kcal_100g":260,"carbohydrates_100g":67,"proteins_100g":0,"fat_100g":0"""
            )
        )!!

        assertNull(food.servingSizeGrams)
        assertNull(food.nutritionPer100g)
        assertEquals("100 ml", food.servingSize)
        assertEquals(67.0, food.nutrition.carbohydrate, 0.0)
    }

    @Test
    fun volumeOnlyServingStringWithoutUnitFieldHasNoGramBasis() {
        val food = api.parseProduct(
            product(
                """"serving_size":"25 cl",""",
                """"energy-kcal_100g":42,"carbohydrates_100g":10.6,"proteins_100g":0,"fat_100g":0"""
            )
        )!!

        assertNull(food.servingSizeGrams)
        assertNull(food.nutritionPer100g)
    }

    @Test
    fun missingCarbohydratesSkipsProduct() {
        assertNull(api.parseProduct(product("", """"energy-kcal_100g":100,"proteins_100g":5,"fat_100g":2""")))
    }
}
