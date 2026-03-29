package app.aaps.plugins.sync.meallogger

import android.app.Dialog
import android.content.Context
import android.os.Bundle
import android.view.Window
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.aaps.plugins.sync.R
import app.aaps.plugins.sync.meallogger.models.MealComponent
import app.aaps.plugins.sync.meallogger.models.MealComposition
import app.aaps.plugins.sync.meallogger.models.combineNutrition
import app.aaps.plugins.sync.meallogger.models.NutritionData
import java.util.Collections

/**
 * Dialog for building composed meals from multiple food items
 */
class MealBuilderDialog(
    context: Context,
    private val initialComponents: List<MealComponent>,
    private val initialMealName: String? = null,
    private val existingMealId: String? = null,
    private val dismissAfterSave: Boolean = false,
    private val onMealComposed: (MealComposition) -> Unit,
    private val onSaveTemplate: (MealComposition) -> Unit
) : Dialog(context) {

    private val components = initialComponents.toMutableList()
    private lateinit var componentsAdapter: ComponentsAdapter
    private lateinit var totalNutritionText: TextView
    private lateinit var mealNameInput: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        setContentView(R.layout.dialog_meal_builder)
        
        setupViews()
        setupRecyclerView()
        updateTotalNutrition()
    }

    private fun setupViews() {
        mealNameInput = findViewById(R.id.dialog_meal_name_input)
        totalNutritionText = findViewById(R.id.dialog_total_nutrition)

        initialMealName?.let { mealNameInput.setText(it) }
        
        findViewById<Button>(R.id.dialog_log_meal_button).setOnClickListener {
            if (components.isEmpty()) {
                Toast.makeText(context, R.string.meal_logger_add_components_first, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            
            val name = mealNameInput.text.toString().ifEmpty {
                context.getString(R.string.meal_logger_composed_meal)
            }
            
            val composition = MealComposition(
                id = existingMealId ?: java.util.UUID.randomUUID().toString(),
                name = name,
                components = components.toList()
            )
            
            onMealComposed(composition)
            dismiss()
        }
        
        findViewById<Button>(R.id.dialog_save_meal_button).setOnClickListener {
            // Save as template for future use
            if (components.isEmpty()) {
                Toast.makeText(context, R.string.meal_logger_add_components_first, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            
            val name = mealNameInput.text.toString().ifEmpty {
                context.getString(R.string.meal_logger_composed_meal)
            }
            
            val composition = MealComposition(
                id = existingMealId ?: java.util.UUID.randomUUID().toString(),
                name = name,
                components = components.toList()
            )
            
            onSaveTemplate(composition)

            if (dismissAfterSave) {
                dismiss()
            }
        }
        
        findViewById<Button>(R.id.dialog_search_scan_button).setOnClickListener {
            // Dismiss to go back to main fragment for search/scan
            dismiss()
        }
        
        findViewById<Button>(R.id.dialog_add_current_button).setOnClickListener {
            // Add currently selected food from fragment
            Toast.makeText(context, R.string.meal_logger_add_from_main, Toast.LENGTH_SHORT).show()
            dismiss()
        }
    }

    private fun setupRecyclerView() {
        val recyclerView = findViewById<RecyclerView>(R.id.dialog_components_recycler)
        
        componentsAdapter = ComponentsAdapter(components) {
            updateTotalNutrition()
        }
        
        recyclerView.apply {
            layoutManager = LinearLayoutManager(context)
            adapter = componentsAdapter
        }
        
        // Enable drag to reorder and swipe to delete
        val touchHelper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN,
            ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT
        ) {
            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean {
                val from = viewHolder.adapterPosition
                val to = target.adapterPosition
                Collections.swap(components, from, to)
                componentsAdapter.notifyItemMoved(from, to)
                return true
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                val position = viewHolder.adapterPosition
                components.removeAt(position)
                componentsAdapter.notifyItemRemoved(position)
                updateTotalNutrition()
            }
        })
        
        touchHelper.attachToRecyclerView(recyclerView)
    }

    private fun updateTotalNutrition() {
        if (components.isEmpty()) {
            totalNutritionText.text = context.getString(R.string.meal_logger_no_components)
            return
        }
        
        val totalNutrition = components.fold(NutritionData()) { acc, component ->
            combineNutrition(acc, component.getTotalNutrition())
        }
        
        val netCarbs = totalNutrition.getNetCarbs()
        
        totalNutritionText.text = context.getString(
            R.string.meal_logger_total_nutrition_format,
            totalNutrition.calories,
            totalNutrition.carbohydrate,
            netCarbs,
            totalNutrition.protein,
            totalNutrition.totalFat
        )
    }

    // ========== Adapter ==========

    inner class ComponentsAdapter(
        private val items: MutableList<MealComponent>,
        private val onChanged: () -> Unit
    ) : RecyclerView.Adapter<ComponentsAdapter.ViewHolder>() {

        override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): ViewHolder {
            val view = android.view.LayoutInflater.from(parent.context)
                .inflate(R.layout.item_meal_component, parent, false)
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            holder.bind(items[position])
        }

        override fun getItemCount() = items.size

        inner class ViewHolder(itemView: android.view.View) : RecyclerView.ViewHolder(itemView) {
            fun bind(component: MealComponent) {
                itemView.findViewById<TextView>(R.id.component_name).text = component.name
                itemView.findViewById<TextView>(R.id.component_quantity).text = 
                    "${component.quantity} ${component.quantityUnit}"
                
                val nutrition = component.getTotalNutrition()
                itemView.findViewById<TextView>(R.id.component_nutrition).text =
                    "${nutrition.calories.toInt()} cal | ${nutrition.carbohydrate.toInt()}g carbs"
            }
        }
    }
}
