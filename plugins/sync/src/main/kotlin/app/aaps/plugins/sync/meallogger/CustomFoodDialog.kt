package app.aaps.plugins.sync.meallogger

import android.app.Dialog
import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.Window
import android.widget.Button
import android.widget.Toast
import app.aaps.plugins.sync.R
import app.aaps.plugins.sync.meallogger.models.FoodProduct
import app.aaps.plugins.sync.meallogger.models.NutritionData
import com.google.android.material.textfield.TextInputEditText
import java.util.UUID

internal fun parseCustomServingLabel(label: String?): Pair<String, String>? {
    val match = label?.trim()?.let { """(\d+(?:\.\d+)?)\s*(.*)""".toRegex().matchEntire(it) } ?: return null
    return match.groupValues[1] to match.groupValues[2].ifBlank { "serving" }
}

/**
 * Dialog for creating custom food items with manual nutrition entry
 */
class CustomFoodDialog(
    context: Context,
    private val onFoodCreated: (FoodProduct) -> Unit,
    private val existingFood: FoodProduct? = null
) : Dialog(context) {

    private lateinit var nameInput: TextInputEditText
    private lateinit var brandInput: TextInputEditText
    private lateinit var servingSizeInput: TextInputEditText
    private lateinit var servingUnitInput: TextInputEditText
    private lateinit var caloriesInput: TextInputEditText
    private lateinit var carbsInput: TextInputEditText
    private lateinit var proteinInput: TextInputEditText
    private lateinit var fatInput: TextInputEditText
    private lateinit var fiberInput: TextInputEditText
    private lateinit var sugarInput: TextInputEditText
    private lateinit var sugarAlcoholsInput: TextInputEditText
    private lateinit var sodiumInput: TextInputEditText
    private lateinit var saveButton: Button
    private lateinit var cancelButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        setContentView(R.layout.dialog_custom_food)

        // Set dialog width to match parent
        window?.setLayout(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT
        )

        initViews()
        setupListeners()
        
        // If editing existing food, populate fields
        existingFood?.let { populateFields(it) }
    }

    private fun initViews() {
        nameInput = findViewById(R.id.custom_food_name)
        brandInput = findViewById(R.id.custom_food_brand)
        servingSizeInput = findViewById(R.id.custom_food_serving_size)
        servingUnitInput = findViewById(R.id.custom_food_serving_unit)
        caloriesInput = findViewById(R.id.custom_food_calories)
        carbsInput = findViewById(R.id.custom_food_carbs)
        proteinInput = findViewById(R.id.custom_food_protein)
        fatInput = findViewById(R.id.custom_food_fat)
        fiberInput = findViewById(R.id.custom_food_fiber)
        sugarInput = findViewById(R.id.custom_food_sugar)
        sugarAlcoholsInput = findViewById(R.id.custom_food_sugar_alcohols)
        sodiumInput = findViewById(R.id.custom_food_sodium)
        saveButton = findViewById(R.id.custom_food_save_button)
        cancelButton = findViewById(R.id.custom_food_cancel_button)

        // Set default values
        servingSizeInput.setText("1")
        servingUnitInput.setText("serving")
    }

    private fun setupListeners() {
        saveButton.setOnClickListener {
            if (validateInput()) {
                val food = createFoodProduct()
                onFoodCreated(food)
                dismiss()
            }
        }

        cancelButton.setOnClickListener {
            dismiss()
        }
    }

    private fun populateFields(food: FoodProduct) {
        val serving = parseCustomServingLabel(food.servingSize)
        nameInput.setText(food.name)
        brandInput.setText(food.brand ?: "")
        servingSizeInput.setText(serving?.first ?: food.servingSizeGrams?.toString() ?: "1")
        servingUnitInput.setText(serving?.second ?: "serving")
        caloriesInput.setText(food.nutrition.calories.toString())
        carbsInput.setText(food.nutrition.carbohydrate.toString())
        proteinInput.setText(food.nutrition.protein.toString())
        fatInput.setText(food.nutrition.totalFat.toString())
        fiberInput.setText((food.nutrition.fiber ?: 0.0).toString())
        sugarInput.setText((food.nutrition.sugar ?: 0.0).toString())
        sugarAlcoholsInput.setText((food.nutrition.sugarAlcohols ?: 0.0).toString())
        sodiumInput.setText((food.nutrition.sodium ?: 0.0).toString())
    }

    private fun validateInput(): Boolean {
        val name = nameInput.text.toString().trim()
        if (name.isEmpty()) {
            nameInput.error = context.getString(R.string.meal_logger_custom_food_name_required)
            return false
        }

        val carbs = carbsInput.text.toString().toDoubleOrNull()
        if (carbs == null || carbs < 0) {
            carbsInput.error = context.getString(R.string.meal_logger_custom_food_carbs_required)
            return false
        }

        val serving = servingSizeInput.text.toString().toDoubleOrNull()
        if (serving == null || !serving.isFinite() || serving <= 0) {
            servingSizeInput.error = "Enter a positive serving size"
            return false
        }
        for (field in listOf(caloriesInput, proteinInput, fatInput, fiberInput, sugarInput, sugarAlcoholsInput, sodiumInput)) {
            if (field.text.isNullOrBlank()) continue
            val value = field.text.toString().toDoubleOrNull()
            if (value == null || !value.isFinite() || value < 0) {
                field.error = "Enter a non-negative number"
                return false
            }
        }
        return true
    }

    private fun createFoodProduct(): FoodProduct {
        val name = nameInput.text.toString().trim()
        val brand = brandInput.text.toString().trim().takeIf { it.isNotEmpty() }
        val servingSizeValue = servingSizeInput.text.toString().toDoubleOrNull() ?: 1.0
        val servingUnit = servingUnitInput.text.toString().trim().takeIf { it.isNotEmpty() } ?: "serving"

        val calories = caloriesInput.text.toString().toDoubleOrNull() ?: 0.0
        val carbs = carbsInput.text.toString().toDoubleOrNull() ?: 0.0
        val protein = proteinInput.text.toString().toDoubleOrNull() ?: 0.0
        val fat = fatInput.text.toString().toDoubleOrNull() ?: 0.0
        val fiber = fiberInput.text.toString().toDoubleOrNull()
        val sugar = sugarInput.text.toString().toDoubleOrNull()
        val sugarAlcohols = sugarAlcoholsInput.text.toString().toDoubleOrNull()
        val sodium = sodiumInput.text.toString().toDoubleOrNull()

        val nutrition = NutritionData(
            calories = calories,
            carbohydrate = carbs,
            protein = protein,
            totalFat = fat,
            fiber = fiber,
            sugar = sugar,
            sugarAlcohols = sugarAlcohols,
            sodium = sodium
        )

        // Convert to grams if unit is oz
        val servingSizeGrams = when (servingUnit.lowercase()) {
            "g", "gram", "grams" -> servingSizeValue
            "oz", "ounce", "ounces" -> servingSizeValue * 28.3495
            else -> null
        }

        // Calculate per-100g values if serving size is provided in grams (or converted to grams)
        val nutritionPer100g = if (servingSizeGrams != null) {
            val factor = 100.0 / servingSizeGrams
            NutritionData(
                calories = calories * factor,
                carbohydrate = carbs * factor,
                protein = protein * factor,
                totalFat = fat * factor,
                fiber = fiber?.let { it * factor },
                sugar = sugar?.let { it * factor },
                sugarAlcohols = sugarAlcohols?.let { it * factor },
                sodium = sodium?.let { it * factor }
            )
        } else null

        // Generate a unique barcode for custom foods
        val barcode = existingFood?.barcode ?: "CUSTOM_${UUID.randomUUID().toString().take(8)}"

        return FoodProduct(
            barcode = barcode,
            name = name,
            brand = brand,
            servingSize = "$servingSizeValue $servingUnit",
            servingSizeGrams = servingSizeGrams,
            nutrition = nutrition,
            nutritionPer100g = nutritionPer100g,
            isNutritionPer100g = false
        )
    }

}
