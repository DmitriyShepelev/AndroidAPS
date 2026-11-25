package app.aaps.plugins.sync.meallogger

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.AapsSchedulers
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.sharedPreferences.SP
import app.aaps.plugins.sync.R
import app.aaps.plugins.sync.databinding.FragmentMealLoggerBinding
import app.aaps.plugins.sync.meallogger.events.*
import app.aaps.plugins.sync.meallogger.models.*
import dagger.android.support.DaggerFragment
import io.reactivex.rxjava3.disposables.CompositeDisposable
import io.reactivex.rxjava3.kotlin.plusAssign
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import org.json.JSONObject
import javax.inject.Inject

/**
 * Fragment for the Meal Logger plugin UI
 */
class MealLoggerFragment : DaggerFragment() {

    @Inject lateinit var aapsLogger: AAPSLogger
    @Inject lateinit var rh: ResourceHelper
    @Inject lateinit var rxBus: RxBus
    @Inject lateinit var aapsSchedulers: AapsSchedulers
    @Inject lateinit var mealLoggerPlugin: MealLoggerPlugin
    @Inject lateinit var sp: SP

    private var _binding: FragmentMealLoggerBinding? = null
    private val binding get() = _binding!!

    private val disposable = CompositeDisposable()
    
    private var searchResultsAdapter: FoodSearchAdapter? = null
    private var favoriteMealsAdapter: FavoriteMealsAdapter? = null
    private var favoriteFoodsAdapter: FavoriteFoodsAdapter? = null
    private var customFoodsAdapter: CustomFoodsAdapter? = null
    private var mealComponentsAdapter: MealComponentsAdapter? = null
    private var recentMealsAdapter: RecentMealsAdapter? = null
    
    private var editingComponentIndex: Int? = null
    private var latestSearchQuery: String? = null
    // ID of the favorite meal currently loaded/being edited, if any
    private var currentMealId: String? = null

    private enum class SavedTab { RECENT, MEALS, FOODS, MY_FOODS }

    private var savedTab = SavedTab.RECENT
    private var savedLimit = SAVED_PAGE_SIZE
    private var allSearchResults: List<FoodProduct> = emptyList()
    private var resultsLimit = RESULTS_PAGE_SIZE

    // Current food product being configured
    private var currentProduct: FoodProduct? = null
    
    // Meal composition builder
    private val mealComponents = mutableListOf<MealComponent>()

    /**
     * Calculate nutrition for a given quantity in grams.
     * If nutritionPer100g is available, use it directly.
     * Otherwise, derive from per-serving nutrition using servingSizeGrams.
     */
    private fun calculateNutritionForGrams(product: FoodProduct, grams: Double): NutritionData {
        // If we have per-100g data, use it directly
        if (product.nutritionPer100g != null) {
            val factor = grams / 100.0
            return scaleNutrition(product.nutritionPer100g, factor)
        }
        
        // Try to get servingSizeGrams, or parse it from servingSize string
        var servingSizeGrams = product.servingSizeGrams
        if (servingSizeGrams == null || servingSizeGrams <= 0) {
            servingSizeGrams = parseServingSizeGrams(product.servingSize)
        }
        
        // If we have serving size in grams, calculate properly
        if (servingSizeGrams != null && servingSizeGrams > 0) {
            val factor = grams / servingSizeGrams
            return scaleNutrition(product.nutrition, factor)
        }
        
        throw IllegalArgumentException("No gram weight is available for ${product.name}; use servings or enter a custom food with a measured weight")
    }
    
    /**
     * Parse serving size string to extract grams.
     * Handles formats like "139g", "1 cup (240g)", "Per serving (139g)", etc.
     */
    private fun parseServingSizeGrams(servingSize: String?): Double? {
        if (servingSize.isNullOrBlank()) return null
        
        // Try to extract numeric value followed by 'g' (grams)
        // Match patterns like "139g", "(139g)", "139 g", "(139 g)"
        val regex = """(\d+(?:\.\d+)?)\s*g(?:\b|[^a-z])""".toRegex(RegexOption.IGNORE_CASE)
        val match = regex.find(servingSize)
        
        return match?.groupValues?.get(1)?.toDoubleOrNull()
    }

    /**
     * Scale nutrition data by a factor.
     */
    private fun scaleNutrition(nutrition: NutritionData, factor: Double): NutritionData {
        return nutrition.copy(
            calories = nutrition.calories * factor,
            carbohydrate = nutrition.carbohydrate * factor,
            protein = nutrition.protein * factor,
            totalFat = nutrition.totalFat * factor,
            fiber = (nutrition.fiber ?: 0.0) * factor,
            sugar = (nutrition.sugar ?: 0.0) * factor,
            sugarAlcohols = (nutrition.sugarAlcohols ?: 0.0) * factor,
            sodium = (nutrition.sodium ?: 0.0) * factor,
            saturatedFat = (nutrition.saturatedFat ?: 0.0) * factor,
            transFat = (nutrition.transFat ?: 0.0) * factor
        )
    }

    private val barcodeScannerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val barcode = result.data?.getStringExtra(BarcodeScannerActivity.EXTRA_BARCODE)
            barcode?.let { lookupBarcode(it) }
        }
    }

    private var exportFrom = 0L
    private var exportUntil = 0L
    private val exportLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            val resolver = requireContext().applicationContext.contentResolver
            mealLoggerPlugin.exportJournalTo(resolver, uri, exportFrom, exportUntil) { result ->
                if (_binding == null || !isAdded) return@exportJournalTo
                result.onSuccess {
                    updateBackupStatus()
                    showStatus(rh.gs(R.string.meal_logger_export_done))
                }.onFailure { showError(it.message ?: "Export failed") }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        exportFrom = savedInstanceState?.getLong("journal_export_from") ?: 0L
        exportUntil = savedInstanceState?.getLong("journal_export_until") ?: 0L
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putLong("journal_export_from", exportFrom)
        outState.putLong("journal_export_until", exportUntil)
        super.onSaveInstanceState(outState)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentMealLoggerBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        
        setupUI()
        setupAdapters()
        setupClickListeners()
        subscribeToEvents()
        
        updateFavorites()
        updateBackupStatus()
    }

    private fun setupUI() {
        showStatus(null)
        binding.servingSizeInput.setText("1.0")
        binding.quantityUnitSpinner.setSelection(0) // "servings" by default
        
        // Hide/show AI suggestion button based on preference
        val aiSuggestionsEnabled = sp.getBoolean("meal_logger_ai_suggestion_enabled", false)
        binding.getAiSuggestionButton.visibility = if (aiSuggestionsEnabled) View.VISIBLE else View.GONE
        
        // Enable scrolling for AI dose suggestion TextView
        binding.aiDoseSuggestion.setTextIsSelectable(true)
        binding.aiDoseSuggestion.setOnTouchListener { v, event ->
            v.parent.requestDisallowInterceptTouchEvent(true)
            if ((event.action and android.view.MotionEvent.ACTION_MASK) == android.view.MotionEvent.ACTION_UP) {
                v.parent.requestDisallowInterceptTouchEvent(false)
            }
            false
        }
        
        setupSearchListeners()
    }

    private fun setupSearchListeners() {
        // Typing filters saved items immediately; databases are queried only on Search.
        binding.searchInput.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                if (_binding == null) return
                savedLimit = SAVED_PAGE_SIZE
                refreshSavedList()
                if (s.isNullOrBlank()) hideSearchResults()
            }
        })
        binding.searchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) {
                binding.searchButton.performClick()
                true
            } else false
        }
        binding.savedTabs.addOnTabSelectedListener(object : com.google.android.material.tabs.TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: com.google.android.material.tabs.TabLayout.Tab) {
                savedTab = SavedTab.entries[tab.position]
                savedLimit = SAVED_PAGE_SIZE
                refreshSavedList()
            }

            override fun onTabUnselected(tab: com.google.android.material.tabs.TabLayout.Tab) {}
            override fun onTabReselected(tab: com.google.android.material.tabs.TabLayout.Tab) {}
        })
        binding.savedShowMore.setOnClickListener {
            savedLimit += SAVED_PAGE_SIZE
            refreshSavedList()
        }
        binding.resultsShowMore.setOnClickListener {
            resultsLimit += RESULTS_PAGE_SIZE
            renderSearchResults()
        }
    }

    /** Shows a short message under the search card, or hides the line when there is nothing to say. */
    private fun showStatus(message: String?, isError: Boolean = false) {
        val view = _binding?.statusText ?: return
        view.text = message.orEmpty()
        view.visibility = if (message.isNullOrBlank()) View.GONE else View.VISIBLE
        view.setTextColor(
            com.google.android.material.color.MaterialColors.getColor(
                view,
                if (isError) com.google.android.material.R.attr.colorError else com.google.android.material.R.attr.colorOnSurfaceVariant
            )
        )
    }

    private fun scrollTo(target: View) {
        val b = _binding ?: return
        b.scrollView.post { _binding?.scrollView?.smoothScrollTo(0, (target.top - 16).coerceAtLeast(0)) }
    }

    private fun hideSearchResults() {
        latestSearchQuery = null
        allSearchResults = emptyList()
        searchResultsAdapter?.submitList(emptyList())
        binding.searchResultsSection.visibility = View.GONE
        binding.searchProgressBar.visibility = View.GONE
    }

    private fun currentFilter(): String = _binding?.searchInput?.text?.toString()?.trim().orEmpty()

    /** Shows the selected saved tab, filtered by the search field and capped so long lists don't load all at once. */
    private fun refreshSavedList() {
        val b = _binding ?: return
        val query = currentFilter()
        val (adapter, items, emptyText) = when (savedTab) {
            SavedTab.RECENT -> Triple(recentMealsAdapter, mealLoggerPlugin.searchRecentMeals(query), R.string.meal_logger_empty_recent)
            SavedTab.MEALS -> Triple(favoriteMealsAdapter, mealLoggerPlugin.searchFavoriteMeals(query), R.string.meal_logger_empty_meals)
            SavedTab.FOODS -> Triple(favoriteFoodsAdapter, mealLoggerPlugin.searchFavoriteFoods(query), R.string.meal_logger_empty_foods)
            SavedTab.MY_FOODS -> Triple(customFoodsAdapter, mealLoggerPlugin.searchCustomFoods(query), R.string.meal_logger_empty_my_foods)
        }
        if (b.savedRecycler.adapter !== adapter) b.savedRecycler.adapter = adapter
        val visible = items.take(savedLimit)
        @Suppress("UNCHECKED_CAST")
        when (adapter) {
            is RecentMealsAdapter -> adapter.submitList(visible as List<MealEntry>)
            is FavoriteMealsAdapter -> adapter.submitList(visible as List<MealEntry>)
            is FavoriteFoodsAdapter -> adapter.submitList(visible as List<FoodProduct>)
            is CustomFoodsAdapter -> adapter.submitList(visible as List<FoodProduct>)
        }
        b.savedTitle.text = rh.gs(if (query.isEmpty()) R.string.meal_logger_saved else R.string.meal_logger_saved_matches)
        b.savedEmpty.text = if (query.isEmpty()) rh.gs(emptyText) else rh.gs(R.string.meal_logger_empty_matches, query)
        b.savedEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        b.savedRecycler.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
        b.savedShowMore.visibility = if (items.size > savedLimit) View.VISIBLE else View.GONE
    }

    private fun renderSearchResults() {
        val b = _binding ?: return
        searchResultsAdapter?.submitList(allSearchResults.take(resultsLimit))
        b.resultsShowMore.visibility = if (allSearchResults.size > resultsLimit) View.VISIBLE else View.GONE
    }

    private fun setupAdapters() {
        fun RecyclerView.setupList() {
            layoutManager = LinearLayoutManager(context)
            addItemDecoration(
                com.google.android.material.divider.MaterialDividerItemDecoration(context, LinearLayoutManager.VERTICAL).apply {
                    isLastItemDecorated = false
                    dividerInsetStart = (16 * resources.displayMetrics.density).toInt()
                    dividerInsetEnd = (16 * resources.displayMetrics.density).toInt()
                }
            )
        }

        searchResultsAdapter = FoodSearchAdapter(
            onItemClicked = { product -> onFoodProductSelected(product) },
            onFavoriteClicked = { product -> toggleFoodFavorite(product) },
            isFavorited = { barcode -> mealLoggerPlugin.isFoodFavorited(barcode) }
        )
        binding.searchResultsRecycler.setupList()
        binding.searchResultsRecycler.adapter = searchResultsAdapter

        favoriteMealsAdapter = FavoriteMealsAdapter(
            onMealClicked = { meal -> onFavoriteMealSelected(meal) },
            onEditClicked = { meal -> onEditFavoriteMealSelected(meal) },
            onRemoveClicked = { meal -> removeMealFromFavorites(meal) }
        )
        favoriteFoodsAdapter = FavoriteFoodsAdapter(
            onFoodClicked = { food -> onFavoriteFoodSelected(food) },
            onRemoveClicked = { food -> removeFoodFromFavorites(food) }
        )
        customFoodsAdapter = CustomFoodsAdapter(
            onFoodClicked = { food -> onCustomFoodSelected(food) },
            onEditClicked = { food -> showEditCustomFoodDialog(food) },
            onRemoveClicked = { food -> removeCustomFood(food) }
        )
        recentMealsAdapter = RecentMealsAdapter(
            onMealClicked = { meal -> onRecentMealSelected(meal) },
            onEditClicked = { meal -> onEditRecentMeal(meal) }
        )
        binding.savedRecycler.setupList()

        mealComponentsAdapter = MealComponentsAdapter(
            onItemClicked = { index, component ->
                onMealComponentSelected(index, component)
            },
            onRemoveClicked = { index, component ->
                removeMealComponent(index, component)
            }
        )
        binding.mealComponentsRecycler.setupList()
        binding.mealComponentsRecycler.adapter = mealComponentsAdapter
    }

    private fun setupClickListeners() {
        binding.journalInjectionButton.setOnClickListener { showInjectionDialog() }
        binding.journalWorkoutButton.setOnClickListener { logWorkout() }
        binding.journalCheckinButton.setOnClickListener { showCheckinDialog() }
        binding.journalLowButton.setOnClickListener { showLowTreatmentDialog() }
        binding.journalHistoryButton.setOnClickListener { showJournalHistory() }
        binding.journalExportButton.setOnClickListener { chooseExportRange() }

        // Scan barcode button
        binding.scanBarcodeButton.setOnClickListener {
            val intent = Intent(requireContext(), BarcodeScannerActivity::class.java)
            barcodeScannerLauncher.launch(intent)
        }
        setupMealClickListeners()
    }

    private fun updateBackupStatus() {
        val lastExport = sp.getLong("meal_logger_last_export", 0L)
        binding.journalBackupStatus.text = if (lastExport == 0L) {
            rh.gs(R.string.meal_logger_no_backup)
        } else {
            rh.gs(R.string.meal_logger_last_backup, SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()).format(Date(lastExport)))
        }
    }

    private fun showInjectionDialog(existing: JournalEvent? = null) {
        val eventId = existing?.id ?: java.util.UUID.randomUUID().toString()
        val legacy = existing != null && !existing.data.has("aapsLinkState")
        val types = arrayOf("Lyumjev", "Regular Insulin")
        val fields = android.widget.LinearLayout(requireContext()).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(48, 16, 48, 0)
        }
        val type = android.widget.Spinner(requireContext()).apply {
            adapter = android.widget.ArrayAdapter(requireContext(), android.R.layout.simple_spinner_dropdown_item, types)
            setSelection(types.indexOf(existing?.data?.optString("insulinType")).coerceAtLeast(0))
        }
        val units = android.widget.EditText(requireContext()).apply {
            hint = rh.gs(R.string.meal_logger_insulin_units_hint)
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
            existing?.let { setText(it.data.getDouble("units").toString()) }
        }
        var takenAt = existing?.timestamp ?: System.currentTimeMillis()
        val time = android.widget.TextView(requireContext()).apply {
            setPadding(0, 24, 0, 24)
        }
        fun displayTime() {
            time.text = rh.gs(
                R.string.meal_logger_insulin_time,
                SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()).format(Date(takenAt))
            )
        }
        displayTime()
        time.setOnClickListener { showDateTimePicker(takenAt) { takenAt = it; displayTime() } }
        if (existing == null) addInjectionCorrectionInfo(fields)
        fields.addView(android.widget.TextView(requireContext()).apply { text = rh.gs(R.string.meal_logger_insulin_type) })
        fields.addView(type)
        fields.addView(units)
        fields.addView(time)
        val includeInLoop = android.widget.CheckBox(requireContext()).apply {
            text = rh.gs(R.string.meal_logger_count_in_loop)
            isChecked = existing?.data?.optBoolean("accountInLoop", false) ?: false
            visibility = if (legacy) View.GONE else View.VISIBLE
        }
        fields.addView(includeInLoop)
        fields.addView(android.widget.TextView(requireContext()).apply {
            text = rh.gs(if (legacy) R.string.meal_logger_legacy_journal_note else R.string.meal_logger_journal_injection_note)
        })
        val dialog = AlertDialog.Builder(requireContext())
            .setTitle(R.string.meal_logger_record_injection).setView(fields)
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel, null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val dose = units.text.toString().toDoubleOrNull()
                if (dose == null || !dose.isFinite() || dose <= 0 || takenAt > System.currentTimeMillis() + 60000L) {
                    units.error = rh.gs(R.string.meal_logger_insulin_units_hint)
                    return@setOnClickListener
                }
                val button = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                button.isEnabled = false
                mealLoggerPlugin.saveJournalEvent(
                    "injection", takenAt, JSONObject().put("insulinType", types[type.selectedItemPosition])
                        .put("units", dose).put("accountInLoop", includeInLoop.isChecked),
                    eventId, isEdit = existing != null
                ) { result ->
                    if (_binding == null || !isAdded) return@saveJournalEvent
                    result.onSuccess {
                        showStatus(rh.gs(if (legacy) R.string.meal_logger_local_saved else R.string.meal_logger_injection_saved))
                        dialog.dismiss()
                    }.onFailure {
                        button.isEnabled = true
                        showError("Injection may be pending in AAPS; retry this same entry. ${it.message ?: "Unknown error"}")
                    }
                }
            }
        }
        dialog.show()
    }

    private fun addInjectionCorrectionInfo(fields: android.widget.LinearLayout) {
        val correction = mealLoggerPlugin.calculateCorrectionDose()
        if (correction == null) {
            fields.addView(android.widget.TextView(requireContext()).apply {
                text = rh.gs(R.string.meal_logger_correction_unavailable)
                setPadding(0, 0, 0, 16)
            })
            return
        }
        val dose = correction.correctionDose
        fields.addView(android.widget.TextView(requireContext()).apply {
            text = rh.gs(R.string.meal_logger_correction_dose, dose)
            textSize = 16f
            setTypeface(null, android.graphics.Typeface.BOLD)
            val typedValue = android.util.TypedValue()
            when {
                dose > 0.5 -> {
                    context.theme.resolveAttribute(com.google.android.material.R.attr.colorError, typedValue, true)
                    setTextColor(typedValue.data)
                }
                dose < -0.5 -> {
                    context.theme.resolveAttribute(androidx.appcompat.R.attr.colorPrimary, typedValue, true)
                    setTextColor(typedValue.data)
                }
                else -> setTextColor(android.graphics.Color.GRAY)
            }
        })
        fields.addView(android.widget.TextView(requireContext()).apply {
            text = if (mealLoggerPlugin.isUserUsingMmolL()) {
                rh.gs(
                    R.string.meal_logger_correction_info_mmol,
                    correction.currentBgMgdl / 18.0, correction.targetBgMgdl / 18.0, correction.isfMgdl / 18.0
                )
            } else {
                rh.gs(R.string.meal_logger_correction_info, correction.currentBgMgdl, correction.targetBgMgdl, correction.isfMgdl)
            }
        })
        fields.addView(android.widget.TextView(requireContext()).apply {
            text = rh.gs(
                when {
                    dose > 0.5 -> R.string.meal_logger_correction_above_target
                    dose < -0.5 -> R.string.meal_logger_correction_below_target
                    else -> R.string.meal_logger_correction_on_target
                }
            )
            setPadding(0, 0, 0, 16)
        })
    }

    /** One tap records a workout at the current time; name, time and notes can be corrected from History. */
    private fun logWorkout() {
        val button = _binding?.journalWorkoutButton ?: return
        val title = sp.getString("meal_logger_last_workout", "Gym: cardio + strength").ifBlank { "Gym: cardio + strength" }
        button.isEnabled = false
        mealLoggerPlugin.saveJournalEvent(
            "workout", System.currentTimeMillis(), JSONObject().put("name", title), java.util.UUID.randomUUID().toString()
        ) { saved ->
            val b = _binding ?: return@saveJournalEvent
            b.journalWorkoutButton.isEnabled = true
            if (!isAdded) return@saveJournalEvent
            saved.onSuccess { showStatus(rh.gs(R.string.meal_logger_workout_logged, title)) }
                .onFailure { showError(it.message ?: "Could not log workout") }
        }
    }

    private fun showCheckinDialog(existing: JournalEvent? = null) {
        val ctx = requireContext()
        val eventId = existing?.id ?: java.util.UUID.randomUUID().toString()
        val data = existing?.data
        var time = existing?.timestamp ?: System.currentTimeMillis()
        val fields = android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(48, 16, 48, 0)
        }
        val timeText = android.widget.TextView(ctx).apply { setPadding(0, 16, 0, 16) }
        val format = SimpleDateFormat("MMM d, h:mm a", Locale.getDefault())
        fun updateTime() { timeText.text = rh.gs(R.string.meal_logger_entry_time, format.format(Date(time))) }
        updateTime()
        timeText.setOnClickListener { showDateTimePicker(time) { time = it; updateTime() } }
        val hunger = ratingGroup(data?.let { optRating(it, "hunger") })
        val energy = ratingGroup(data?.let { optRating(it, "energy") })
        val weight = android.widget.EditText(ctx).apply {
            hint = rh.gs(R.string.meal_logger_checkin_weight)
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
            if (data?.has("weightLb") == true) setText(data.optDouble("weightLb").toString())
        }
        val note = android.widget.EditText(ctx).apply {
            hint = rh.gs(R.string.meal_logger_checkin_hint)
            setText(data?.optString("note") ?: "")
        }
        fields.addView(timeText)
        fields.addView(label(R.string.meal_logger_checkin_hunger))
        fields.addView(hunger)
        fields.addView(label(R.string.meal_logger_checkin_energy))
        fields.addView(energy)
        fields.addView(weight)
        fields.addView(note)
        val dialog = AlertDialog.Builder(ctx).setTitle(R.string.meal_logger_record_checkin)
            .setView(android.widget.ScrollView(ctx).apply { addView(fields) })
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel, null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val entry = JSONObject().put("note", note.text.toString().trim())
                selectedRating(hunger)?.let { entry.put("hunger", it) }
                selectedRating(energy)?.let { entry.put("energy", it) }
                val weightText = weight.text.toString().trim()
                if (weightText.isNotEmpty()) {
                    val pounds = weightText.toDoubleOrNull()?.takeIf { it.isFinite() }
                    if (pounds == null) { weight.error = rh.gs(R.string.meal_logger_checkin_weight); return@setOnClickListener }
                    entry.put("weightLb", pounds)
                }
                runCatching { JournalValidation.validateCheckin(entry) }.onFailure {
                    Toast.makeText(ctx, it.message, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val button = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                button.isEnabled = false
                mealLoggerPlugin.saveJournalEvent(JournalValidation.TYPE_CHECKIN, time, entry, eventId, isEdit = existing != null) { saved ->
                    if (_binding == null || !isAdded) return@saveJournalEvent
                    saved.onSuccess { showStatus(rh.gs(R.string.meal_logger_local_saved)); dialog.dismiss() }
                        .onFailure { button.isEnabled = true; showError(it.message ?: "Could not save check-in") }
                }
            }
        }
        dialog.show()
    }

    private fun showLowTreatmentDialog(existing: JournalEvent? = null) {
        val ctx = requireContext()
        val eventId = existing?.id ?: java.util.UUID.randomUUID().toString()
        val data = existing?.data
        var time = existing?.timestamp ?: System.currentTimeMillis()
        val fields = android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(48, 16, 48, 0)
        }
        val timeText = android.widget.TextView(ctx).apply { setPadding(0, 16, 0, 16) }
        val format = SimpleDateFormat("MMM d, h:mm a", Locale.getDefault())
        fun updateTime() { timeText.text = rh.gs(R.string.meal_logger_entry_time, format.format(Date(time))) }
        updateTime()
        timeText.setOnClickListener { showDateTimePicker(time) { time = it; updateTime() } }
        val carbs = android.widget.EditText(ctx).apply {
            hint = rh.gs(R.string.meal_logger_low_carbs)
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(data?.optDouble("carbsGrams")?.let(::formatAmount) ?: sp.getString("meal_logger_last_low_carbs", "16"))
        }
        val product = android.widget.EditText(ctx).apply {
            hint = rh.gs(R.string.meal_logger_low_product)
            setText(data?.optString("product") ?: sp.getString("meal_logger_last_low_product", "Glucose tablets"))
        }
        val glucose = android.widget.EditText(ctx).apply {
            hint = rh.gs(R.string.meal_logger_low_bg)
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            if (data?.has("bgMgdl") == true) setText(formatAmount(data.optDouble("bgMgdl")))
        }
        val reasonLabels = listOf(R.string.meal_logger_low_reason_low, R.string.meal_logger_low_reason_preventive, R.string.meal_logger_low_reason_unknown)
        val currentReason = data?.optString("reason")?.takeIf { it in JournalValidation.LOW_TREATMENT_REASONS } ?: "unknown"
        val reason = android.widget.RadioGroup(ctx)
        JournalValidation.LOW_TREATMENT_REASONS.forEachIndexed { i, value ->
            reason.addView(android.widget.RadioButton(ctx).apply {
                id = View.generateViewId()
                text = rh.gs(reasonLabels[i])
                tag = value
                isChecked = value == currentReason
            })
        }
        fields.addView(timeText)
        fields.addView(carbs)
        fields.addView(product)
        fields.addView(glucose)
        fields.addView(reason)
        fields.addView(android.widget.TextView(ctx).apply {
            text = rh.gs(R.string.meal_logger_low_journal_only)
            textSize = 12f
            setPadding(0, 16, 0, 0)
        })
        val dialog = AlertDialog.Builder(ctx).setTitle(R.string.meal_logger_record_low)
            .setView(android.widget.ScrollView(ctx).apply { addView(fields) })
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel, null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val grams = carbs.text.toString().trim().toDoubleOrNull()?.takeIf { it.isFinite() }
                if (grams == null) { carbs.error = rh.gs(R.string.meal_logger_low_carbs); return@setOnClickListener }
                val entry = JSONObject().put("carbsGrams", grams).put("product", product.text.toString().trim())
                    .put("reason", reason.findViewById<View>(reason.checkedRadioButtonId)?.tag as? String ?: "unknown")
                data?.optBoolean("quick")?.takeIf { it }?.let { entry.put("quick", true) }
                val glucoseText = glucose.text.toString().trim()
                if (glucoseText.isNotEmpty()) {
                    val mgdl = glucoseText.toDoubleOrNull()?.takeIf { it.isFinite() }
                    if (mgdl == null) { glucose.error = rh.gs(R.string.meal_logger_low_bg); return@setOnClickListener }
                    entry.put("bgMgdl", mgdl)
                }
                runCatching { JournalValidation.validateLowTreatment(entry) }.onFailure {
                    Toast.makeText(ctx, it.message, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val button = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                button.isEnabled = false
                mealLoggerPlugin.saveJournalEvent(JournalValidation.TYPE_LOW_TREATMENT, time, entry, eventId, isEdit = existing != null) { saved ->
                    if (_binding == null || !isAdded) return@saveJournalEvent
                    saved.onSuccess {
                        if (existing == null) {
                            sp.putString("meal_logger_last_low_carbs", formatAmount(grams))
                            sp.putString("meal_logger_last_low_product", entry.getString("product"))
                        }
                        showStatus(rh.gs(R.string.meal_logger_local_saved))
                        dialog.dismiss()
                    }.onFailure { button.isEnabled = true; showError(it.message ?: "Could not save low treatment") }
                }
            }
        }
        dialog.show()
    }

    /** Rating 1–5 with a leading "–" choice meaning not rated. */
    private fun ratingGroup(selected: Int?): android.widget.RadioGroup {
        val ctx = requireContext()
        return android.widget.RadioGroup(ctx).apply {
            orientation = android.widget.RadioGroup.HORIZONTAL
            (0..5).forEach { value ->
                addView(android.widget.RadioButton(ctx).apply {
                    id = View.generateViewId()
                    text = if (value == 0) "–" else value.toString()
                    tag = value
                    isChecked = (selected ?: 0) == value
                })
            }
        }
    }

    private fun selectedRating(group: android.widget.RadioGroup): Int? =
        (group.findViewById<View>(group.checkedRadioButtonId)?.tag as? Int)?.takeIf { it in 1..5 }

    private fun optRating(data: JSONObject, key: String): Int? =
        if (data.has(key)) data.optInt(key).takeIf { it in 1..5 } else null

    private fun label(text: Int) = android.widget.TextView(requireContext()).apply {
        this.text = rh.gs(text)
        setPadding(0, 16, 0, 0)
    }

    private fun formatAmount(value: Double): String =
        if (value % 1.0 == 0.0) value.toLong().toString() else value.toString()

    private fun checkinSummary(data: JSONObject): String = listOfNotNull(
        optRating(data, "hunger")?.let { "hunger $it/5" },
        optRating(data, "energy")?.let { "energy $it/5" },
        data.optDouble("weightLb").takeIf { data.has("weightLb") && !it.isNaN() }?.let { "${formatAmount(it)} lb" },
        data.optString("note").takeIf { it.isNotBlank() }
    ).joinToString(" · ")

    private fun showJournalHistory() {
        mealLoggerPlugin.listJournalEvents { result ->
        if (_binding == null || !isAdded) return@listJournalEvents
        result.onSuccess { events ->
                if (events.isEmpty()) {
                    Toast.makeText(context, R.string.meal_logger_empty_history, Toast.LENGTH_SHORT).show()
                    return@onSuccess
                }
                val timeFormat = SimpleDateFormat("MMM d, h:mm a", Locale.getDefault())
                val labels = events.map { event ->
                    val description = when (event.type) {
                        "meal" -> event.data.optString("name")
                        "injection" -> "${event.data.optString("insulinType")}: ${event.data.optDouble("units")} U${if (event.data.optString("aapsLinkState") == "pending") " (AAPS pending; tap to retry)" else ""}"
                        "workout" -> event.data.optString("name") +
                            (workoutDurationMinutes(event)?.let { " ($it min)" } ?: "")
                        JournalValidation.TYPE_CHECKIN -> "Check-in: ${checkinSummary(event.data)}"
                        JournalValidation.TYPE_LOW_TREATMENT -> "Low treatment: ${formatAmount(event.data.optDouble("carbsGrams"))} g ${event.data.optString("product")}" +
                            (if (event.data.has("bgMgdl")) " (BG ${formatAmount(event.data.optDouble("bgMgdl"))})" else "")
                        else -> event.data.optString("note")
                    }
                    "${timeFormat.format(Date(event.timestamp))}  $description"
                }.toTypedArray()
                val historyDialog = AlertDialog.Builder(requireContext()).setTitle(R.string.meal_logger_history_title)
                    .setItems(labels) { _, index ->
                        val event = events[index]
                        when (event.type) {
                            "meal" -> mealLoggerPlugin.mealFromJournal(event)?.let { showLogConfirmationDialog(it, isEditing = true) }
                                ?: showError("Could not read saved meal")
                            "injection" -> showInjectionDialog(event)
                            "checkin" -> showCheckinDialog(event)
                            JournalValidation.TYPE_LOW_TREATMENT -> showLowTreatmentDialog(event)
                            "workout" -> showWorkoutEditDialog(event)
                        }
                    }.setNegativeButton(android.R.string.cancel, null).create()
                historyDialog.listView.setOnItemLongClickListener { _, _, index, _ ->
                    historyDialog.dismiss()
                    confirmDeleteJournalEvent(events[index], labels[index])
                    true
                }
                historyDialog.show()
            }.onFailure { showError(it.message ?: "Could not load journal") }
        }
    }

    private fun workoutDurationMinutes(event: JournalEvent): Long? =
        if (event.data.has("endTimestamp")) Math.round((event.data.getLong("endTimestamp") - event.timestamp) / 60000.0).takeIf { it > 0 }
        else null

    private fun confirmDeleteJournalEvent(event: JournalEvent, label: String) {
        val warning = when {
            event.type == "injection" && event.data.has("aapsLinkState") -> R.string.meal_logger_delete_injection_warning
            event.type == "injection" -> R.string.meal_logger_delete_legacy_injection_warning
            else -> R.string.meal_logger_delete_warning
        }
        AlertDialog.Builder(requireContext()).setTitle(R.string.meal_logger_delete_title)
            .setMessage("$label\n\n${rh.gs(warning)}")
            .setPositiveButton(R.string.meal_logger_delete) { _, _ ->
                mealLoggerPlugin.deleteJournalEvent(event.id) { result ->
                    if (_binding == null || !isAdded) return@deleteJournalEvent
                    result.onSuccess {
                        showStatus(rh.gs(R.string.meal_logger_deleted))
                        showJournalHistory()
                    }.onFailure { showError(it.message ?: "Could not delete entry") }
                }
            }.setNegativeButton(android.R.string.cancel) { _, _ -> showJournalHistory() }
            .show()
    }

    private fun showWorkoutEditDialog(event: JournalEvent) {
        var start = event.timestamp
        val fields = android.widget.LinearLayout(requireContext()).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(48, 16, 48, 0)
        }
        val name = android.widget.EditText(requireContext()).apply {
            hint = rh.gs(R.string.meal_logger_workout_name)
            setText(event.data.getString("name"))
        }
        val startText = android.widget.TextView(requireContext()).apply { setPadding(0, 16, 0, 16) }
        val format = SimpleDateFormat("MMM d, h:mm a", Locale.getDefault())
        fun updateTime() {
            startText.text = rh.gs(R.string.meal_logger_workout_start, format.format(Date(start)))
        }
        updateTime()
        startText.setOnClickListener { showDateTimePicker(start) { start = it; updateTime() } }
        // Duration is stored as endTimestamp so one-tap entries and older start/finish entries share one format.
        val originalDurationMs = if (event.data.has("endTimestamp")) event.data.getLong("endTimestamp") - event.timestamp else null
        val originalDurationText = workoutDurationMinutes(event)?.toString().orEmpty()
        val duration = android.widget.EditText(requireContext()).apply {
            hint = rh.gs(R.string.meal_logger_workout_duration_hint)
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText(originalDurationText)
        }
        val note = android.widget.EditText(requireContext()).apply {
            hint = rh.gs(R.string.meal_logger_workout_details)
            setText(event.data.optString("note"))
        }
        fields.addView(name)
        fields.addView(startText)
        fields.addView(duration)
        fields.addView(note)
        val dialog = AlertDialog.Builder(requireContext()).setTitle(R.string.meal_logger_record_workout)
            .setView(fields).setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel, null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (name.text.isNullOrBlank()) {
                    name.error = rh.gs(R.string.meal_logger_workout_name)
                    return@setOnClickListener
                }
                val durationText = duration.text.toString().trim()
                val durationUnchanged = durationText == originalDurationText
                val minutes = durationText.toIntOrNull()
                if (!durationUnchanged && durationText.isNotEmpty() && (minutes == null || minutes !in 1..1440)) {
                    duration.error = rh.gs(R.string.meal_logger_workout_duration_invalid)
                    return@setOnClickListener
                }
                val title = name.text.toString().trim()
                val data = JSONObject(event.data.toString()).put("name", title)
                    .put("note", note.text.toString())
                // Keep an untouched duration exact (it may be sub-minute or over 24 h on older entries).
                val durationMs = if (durationUnchanged) originalDurationMs else minutes?.let { it * 60000L }
                if (durationMs == null) data.remove("endTimestamp") else data.put("endTimestamp", start + durationMs)
                mealLoggerPlugin.saveJournalEvent("workout", start, data, event.id, isEdit = true) { saved ->
                    saved.onSuccess { sp.putString("meal_logger_last_workout", title) }
                    if (_binding == null || !isAdded) return@saveJournalEvent
                    saved.onSuccess {
                        showStatus(rh.gs(R.string.meal_logger_local_saved))
                        dialog.dismiss()
                    }.onFailure { showError(it.message ?: "Could not update workout") }
                }
            }
        }
        dialog.show()
    }

    private fun chooseExportRange() {
        val options = arrayOf(
            rh.gs(R.string.meal_logger_seven_days),
            rh.gs(R.string.meal_logger_thirty_days),
            rh.gs(R.string.meal_logger_all_history)
        )
        AlertDialog.Builder(requireContext()).setTitle(R.string.meal_logger_choose_range)
            .setItems(options) { _, which ->
                exportUntil = System.currentTimeMillis() + 1L
                exportFrom = when (which) {
                    0 -> exportUntil - 7L * 86400000L
                    1 -> exportUntil - 30L * 86400000L
                    else -> 0L
                }
                exportLauncher.launch("aaps-journal-${SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())}.json")
            }.show()
    }

    private fun setupMealClickListeners() {
        // Create custom food button
        binding.createCustomFoodButton.setOnClickListener {
            showCreateCustomFoodDialog()
        }
        
        // Quick glucose button - logs 4g Lift glucose tablet
        binding.quickGlucoseButton.setOnClickListener {
            logQuickGlucoseTablet()
        }
        
        // Search button
        binding.searchButton.setOnClickListener {
            val query = binding.searchInput.text.toString().trim()
            if (query.isNotEmpty()) {
                searchFood(query)
            } else {
                Toast.makeText(context, R.string.meal_logger_enter_search_query, Toast.LENGTH_SHORT).show()
            }
        }
        
        // Quantity input listener - update nutrition display when quantity changes
        binding.servingSizeInput.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                updateNutritionDisplay()
            }
        })
        
        // Unit spinner listener - update nutrition display when unit changes
        binding.quantityUnitSpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                updateNutritionDisplay()
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
        }
        
        // Add to meal button
        binding.addToMealButton.setOnClickListener {
            addCurrentToMeal()
        }
        
        // Log food button (for single food items in food details section)
        binding.logFoodButton.setOnClickListener {
            logCurrentFood()
        }
        
        // Log meal button (for composed meals in meal composition section)
        binding.logMealButton.setOnClickListener {
            logCurrentMeal()
        }
        
        // Clear meal button
        binding.clearMealButton.setOnClickListener {
            clearCurrentMeal()
        }
        
        // Build meal button (compose multiple items)
        binding.buildMealButton.setOnClickListener {
            saveCurrentMealToFavorites()
        }
        
        // Get AI Suggestion button (preview without logging)
        binding.getAiSuggestionButton.setOnClickListener {
            getAISuggestionPreview()
        }
        
        // Favorite button in food details
        binding.foodDetailFavoriteButton.setOnClickListener {
            currentProduct?.let { product ->
                toggleFoodFavorite(product)
            }
        }
        
        // Dose section click handlers - show calculation breakdown
        binding.foodDoseSection.setOnClickListener {
            currentProduct?.let { product ->
                showDoseCalculationDialog(product = product)
            }
        }
        
        binding.mealDoseSection.setOnClickListener {
            if (mealComponents.isNotEmpty()) {
                showDoseCalculationDialog(isMeal = true)
            }
        }
    }

    private fun showDateTimePicker(initialTime: Long, onTimeSelected: (Long) -> Unit) {
        val calendar = Calendar.getInstance()
        calendar.timeInMillis = initialTime
        val currentYear = calendar.get(Calendar.YEAR)
        val currentMonth = calendar.get(Calendar.MONTH)
        val currentDay = calendar.get(Calendar.DAY_OF_MONTH)
        val currentHour = calendar.get(Calendar.HOUR_OF_DAY)
        val currentMinute = calendar.get(Calendar.MINUTE)
        
        DatePickerDialog(requireContext(), { _, year, month, day ->
            calendar.set(Calendar.YEAR, year)
            calendar.set(Calendar.MONTH, month)
            calendar.set(Calendar.DAY_OF_MONTH, day)
            
            TimePickerDialog(requireContext(), { _, hour, minute ->
                calendar.set(Calendar.HOUR_OF_DAY, hour)
                calendar.set(Calendar.MINUTE, minute)
                
                onTimeSelected(calendar.timeInMillis)
                
            }, currentHour, currentMinute, false).show()
            
        }, currentYear, currentMonth, currentDay).show()
    }
    
    private fun subscribeToEvents() {
        disposable += rxBus
            .toObservable(EventFoodProductFound::class.java)
            .observeOn(aapsSchedulers.main)
            .subscribe({ event ->
                onFoodProductFound(event.product)
            }, { aapsLogger.error(LTag.MEALLOGGER, "Error handling food product found", it) })
        
        disposable += rxBus
            .toObservable(EventBarcodeScanFailed::class.java)
            .observeOn(aapsSchedulers.main)
            .subscribe({ event ->
                showError(event.error)
            }, { aapsLogger.error(LTag.MEALLOGGER, "Error handling barcode scan failed", it) })
        
        disposable += rxBus
            .toObservable(EventFoodSearchResults::class.java)
            .observeOn(aapsSchedulers.main)
            .subscribe({ event ->
                if (event.query == latestSearchQuery) onSearchResults(event.results, event.warnings)
            }, { aapsLogger.error(LTag.MEALLOGGER, "Error handling search results", it) })
        
        disposable += rxBus
            .toObservable(EventMealLogged::class.java)
            .observeOn(aapsSchedulers.main)
            .subscribe({ event ->
                onMealLogged(event.mealEntry, event.insulinDose)
            }, { aapsLogger.error(LTag.MEALLOGGER, "Error handling meal logged", it) })
        
        disposable += rxBus
            .toObservable(EventMealLoggerStatus::class.java)
            .observeOn(aapsSchedulers.main)
            .subscribe({ event ->
                showStatus(event.status, isError = !event.isSuccess)
            }, { aapsLogger.error(LTag.MEALLOGGER, "Error handling status update", it) })
        
        disposable += rxBus
            .toObservable(EventInsulinDoseCalculated::class.java)
            .observeOn(aapsSchedulers.main)
            .subscribe({ event ->
                showInsulinDoseResult(event.result)
            }, { aapsLogger.error(LTag.MEALLOGGER, "Error handling dose calculation", it) })
        
        // Subscribe to AI dose suggestions from the backend
        disposable += rxBus
            .toObservable(EventDiabetesCopilotMealDose::class.java)
            .observeOn(aapsSchedulers.main)
            .subscribe({ event ->
                onAIDoseSuggestionReceived(event)
            }, { aapsLogger.error(LTag.MEALLOGGER, "Error handling AI dose suggestion", it) })
        
        // Subscribe to favorites changes
        disposable += rxBus
            .toObservable(EventFavoritesChanged::class.java)
            .observeOn(aapsSchedulers.main)
            .subscribe({
                updateFavorites()
                searchResultsAdapter?.notifyDataSetChanged()
            }, { aapsLogger.error(LTag.MEALLOGGER, "Error handling favorites changed", it) })
        
        // Subscribe to recent meals updates
        disposable += rxBus
            .toObservable(EventRecentMealsUpdated::class.java)
            .observeOn(aapsSchedulers.main)
            .subscribe({ event ->
                updateRecentMealsDisplay(event.recentMeals)
            }, { aapsLogger.error(LTag.MEALLOGGER, "Error handling recent meals update", it) })
    }
    
    /**
     * Handle AI dose suggestion received from backend
     */
    private fun onAIDoseSuggestionReceived(event: EventDiabetesCopilotMealDose) {
        binding.aiDoseSection.visibility = View.VISIBLE
        binding.aiDoseProgress.visibility = View.GONE
        
        if (event.success && event.suggestion.isNotEmpty()) {
            binding.aiDoseSuggestion.text = event.suggestion
            binding.aiDoseSuggestion.visibility = View.VISIBLE
            binding.aiDoseError.visibility = View.GONE
        } else {
            val errorMessage = event.error ?: rh.gs(R.string.meal_logger_ai_dose_error, "Unknown error")
            binding.aiDoseError.text = rh.gs(R.string.meal_logger_ai_dose_error, errorMessage)
            binding.aiDoseError.visibility = View.VISIBLE
            binding.aiDoseSuggestion.visibility = View.GONE
        }
    }
    
    /**
     * Show loading state for AI dose suggestion
     */
    private fun showAIDoseLoading() {
        binding.aiDoseSection.visibility = View.VISIBLE
        binding.aiDoseProgress.visibility = View.VISIBLE
        binding.aiDoseSuggestion.text = rh.gs(R.string.meal_logger_ai_dose_loading)
        binding.aiDoseSuggestion.visibility = View.VISIBLE
        binding.aiDoseError.visibility = View.GONE
    }

    private fun searchFood(query: String) {
        latestSearchQuery = query
        showStatus(rh.gs(R.string.meal_logger_searching))
        binding.searchProgressBar.visibility = View.VISIBLE
        
        mealLoggerPlugin.searchFood(query) { result ->
            if (_binding == null || !isAdded || query != latestSearchQuery) return@searchFood
            binding.searchProgressBar.visibility = View.GONE
            result.onFailure { error ->
                showError(error.message ?: "Search failed")
            }
        }
    }

    private fun lookupBarcode(barcode: String) {
        showStatus(rh.gs(R.string.meal_logger_looking_up_barcode))
        binding.searchProgressBar.visibility = View.VISIBLE
        
        mealLoggerPlugin.lookupBarcode(barcode) { result ->
            if (_binding == null || !isAdded) return@lookupBarcode
            binding.searchProgressBar.visibility = View.GONE
            result.onFailure { error ->
                showError(error.message ?: "Barcode lookup failed")
            }
        }
    }

    private fun onFoodProductFound(product: FoodProduct) {
        cancelEditMode()
        currentProduct = product
        displayFoodProduct(product)
        showStatus(rh.gs(R.string.meal_logger_product_found))
        scrollTo(binding.foodDetailsSection)
    }

    private fun onSearchResults(results: List<FoodProduct>, warnings: List<String> = emptyList()) {
        allSearchResults = results
        resultsLimit = RESULTS_PAGE_SIZE
        renderSearchResults()
        binding.resultsTitle.text = rh.gs(R.string.meal_logger_results_title, latestSearchQuery.orEmpty())
        binding.resultsSummary.text = if (results.isEmpty()) rh.gs(R.string.meal_logger_no_results)
        else rh.gs(R.string.meal_logger_results_loaded, results.size)
        // Source warnings belong to this result set, so later status messages cannot hide them.
        binding.resultsWarning.text = rh.gs(R.string.meal_logger_results_partial, warnings.joinToString("; "))
        binding.resultsWarning.visibility = if (warnings.isEmpty()) View.GONE else View.VISIBLE
        binding.searchResultsSection.visibility = View.VISIBLE
        showStatus(null)
        scrollTo(binding.searchResultsSection)
    }

    private fun onFoodProductSelected(product: FoodProduct) {
        cancelEditMode()
        currentProduct = product
        displayFoodProduct(product)
        scrollTo(binding.foodDetailsSection)
    }

    private fun basisLabel(product: FoodProduct): String? = when {
        product.isNutritionPer100g -> rh.gs(R.string.meal_logger_basis_per_100g)
        !product.servingSize.isNullOrBlank() -> rh.gs(R.string.meal_logger_basis_per_serving, product.servingSize)
        else -> null
    }

    private fun macroLine(n: NutritionData): String =
        rh.gs(R.string.meal_logger_macro_line, n.calories, n.carbohydrate, n.protein, n.totalFat)

    private fun macroDescription(n: NutritionData): String =
        rh.gs(R.string.meal_logger_macro_line_description, n.calories, n.carbohydrate, n.protein, n.totalFat)

    private fun showMacroTiles(tiles: app.aaps.plugins.sync.databinding.ViewMacroTilesBinding, n: NutritionData) {
        tiles.tileKcalValue.text = rh.gs(R.string.meal_logger_tile_kcal_value, n.calories)
        tiles.tileCarbsValue.text = rh.gs(R.string.meal_logger_tile_gram_value, n.carbohydrate)
        tiles.tileProteinValue.text = rh.gs(R.string.meal_logger_tile_gram_value, n.protein)
        tiles.tileFatValue.text = rh.gs(R.string.meal_logger_tile_gram_value, n.totalFat)
        tiles.tileKcal.contentDescription = rh.gs(R.string.meal_logger_tile_kcal_description, n.calories)
        tiles.tileCarbs.contentDescription = rh.gs(R.string.meal_logger_tile_gram_description, rh.gs(R.string.meal_logger_tile_carbs), n.carbohydrate)
        tiles.tileProtein.contentDescription = rh.gs(R.string.meal_logger_tile_gram_description, rh.gs(R.string.meal_logger_tile_protein), n.protein)
        tiles.tileFat.contentDescription = rh.gs(R.string.meal_logger_tile_gram_description, rh.gs(R.string.meal_logger_tile_fat), n.totalFat)
    }

    /** Prevents a previous food's numbers from staying visible when the new quantity can't be calculated. */
    private fun clearMacroTiles(tiles: app.aaps.plugins.sync.databinding.ViewMacroTilesBinding) {
        listOf(tiles.tileKcalValue, tiles.tileCarbsValue, tiles.tileProteinValue, tiles.tileFatValue).forEach { it.text = "–" }
        listOf(tiles.tileKcal, tiles.tileCarbs, tiles.tileProtein, tiles.tileFat).forEach { it.contentDescription = null }
    }

    private fun displayFoodProduct(product: FoodProduct) {
        binding.apply {
            foodDetailsSection.visibility = View.VISIBLE
            
            foodNameText.text = product.name
            val sourceLine = listOfNotNull(product.brand, product.dataSource?.label).joinToString(" · ")
            foodBrandText.text = sourceLine
            foodBrandText.visibility = if (sourceLine.isNotEmpty()) View.VISIBLE else View.GONE
            
            // Update favorite button state
            val isFav = mealLoggerPlugin.isFoodFavorited(product.barcode)
            foodDetailFavoriteButton.setImageResource(
                if (isFav) R.drawable.ic_favorite_filled else R.drawable.ic_favorite_outline
            )
            foodDetailFavoriteButton.contentDescription = rh.gs(
                if (isFav) R.string.meal_logger_remove_favorite_named else R.string.meal_logger_add_favorite_named, product.name
            )
            
            // Serving info - show what the base serving is
            val baseInfo = if (product.servingSize != null) {
                rh.gs(R.string.meal_logger_per_serving, product.servingSize)
            } else {
                rh.gs(R.string.meal_logger_per_100g)
            }
            servingInfoText.text = baseInfo
            
            // Update scaled nutrition display
            updateNutritionDisplay(product)
        }
    }
    
    /**
     * Updates the nutrition display based on current quantity and unit selection
     */
    private fun updateNutritionDisplay(product: FoodProduct? = currentProduct) {
        product ?: return
        
        val servingSize = binding.servingSizeInput.text.toString().toDoubleOrNull() ?: 1.0
        val unitSelection = binding.quantityUnitSpinner.selectedItemPosition
        
        // Calculate scaled nutrition
        val nutrition = runCatching {
            require(servingSize.isFinite() && servingSize > 0) { "Enter a quantity greater than zero" }
            when (unitSelection) {
                1 -> calculateNutritionForGrams(product, servingSize)
                2 -> calculateNutritionForGrams(product, servingSize * 28.3495)
                else -> scaleNutrition(product.nutrition, servingSize)
            }
        }.getOrElse {
            binding.foodDoseSection.visibility = View.GONE
            binding.netCarbsText.visibility = View.GONE
            binding.fiberText.visibility = View.GONE
            binding.sugarText.visibility = View.GONE
            clearMacroTiles(binding.foodMacroTiles)
            binding.servingSizeLayout.error = it.message
            return
        }
        binding.servingSizeLayout.error = null
        
        binding.apply {
            showMacroTiles(foodMacroTiles, nutrition)
            
            // Net carbs for dosing - always show when food is selected (prominent display)
            netCarbsText.text = rh.gs(R.string.meal_logger_net_carbs_value, nutrition.getNetCarbs())
            netCarbsText.visibility = View.VISIBLE
            
            // Show detailed nutrition if available
            nutrition.fiber?.let {
                fiberText.text = rh.gs(R.string.meal_logger_fiber_value, it)
                fiberText.visibility = View.VISIBLE
            } ?: run { fiberText.visibility = View.GONE }
            
            nutrition.sugar?.let {
                sugarText.text = rh.gs(R.string.meal_logger_sugar_value, it)
                sugarText.visibility = View.VISIBLE
            } ?: run { sugarText.visibility = View.GONE }
        }
        
        // Update inline dose suggestion for the food item
        updateInlineFoodDose(product, nutrition)
    }
    
    /**
     * Update the inline dose suggestion displayed in the food details section
     */
    private fun updateInlineFoodDose(product: FoodProduct, nutrition: NutritionData) {
        if (!sp.getBoolean("meal_logger_show_dose_estimates", false)) {
            binding.foodDoseSection.visibility = View.GONE
            return
        }
        val mealEntry = MealEntry(
            name = product.name,
            servingSize = 1.0,
            nutrition = nutrition,
            source = MealSource.MANUAL
        )
        
        val doseResult = mealLoggerPlugin.getFullInsulinDoseResult(mealEntry)
        
        binding.foodDoseSection.visibility = View.VISIBLE
        binding.foodDoseOptionA.text = rh.gs(R.string.meal_logger_dose_option_a, doseResult.totalRegularDose)
        binding.foodDoseOptionB.text = rh.gs(R.string.meal_logger_dose_option_b, doseResult.totalRapidDose, doseResult.proteinRegular)
        
        // Show correction dose info if available
        if (doseResult.hasCorrectionData()) {
            val correctionDose = doseResult.correctionDose!!
            val currentBgMgdl = doseResult.currentBgMgdl!!
            val targetBgMgdl = doseResult.targetBgMgdl!!
            val isfMgdl = doseResult.isfMgdl!!
            
            binding.foodDoseCorrection.visibility = View.VISIBLE
            binding.foodDoseCorrection.text = rh.gs(R.string.meal_logger_correction_dose, correctionDose)
            
            // Set color based on correction direction
            val typedValue = android.util.TypedValue()
            when {
                correctionDose > 0.5 -> {
                    context?.theme?.resolveAttribute(com.google.android.material.R.attr.colorError, typedValue, true)
                    binding.foodDoseCorrection.setTextColor(typedValue.data)
                }
                correctionDose < -0.5 -> {
                    context?.theme?.resolveAttribute(androidx.appcompat.R.attr.colorPrimary, typedValue, true)
                    binding.foodDoseCorrection.setTextColor(typedValue.data)
                }
                else -> {
                    binding.foodDoseCorrection.setTextColor(android.graphics.Color.GRAY)
                }
            }
            
            // Show BG info
            binding.foodDoseBgInfo.visibility = View.VISIBLE
            binding.foodDoseBgInfo.text = if (mealLoggerPlugin.isUserUsingMmolL()) {
                val currentBgMmol = currentBgMgdl / 18.0
                val targetBgMmol = targetBgMgdl / 18.0
                val isfMmol = isfMgdl / 18.0
                rh.gs(R.string.meal_logger_correction_info_mmol, currentBgMmol, targetBgMmol, isfMmol)
            } else {
                rh.gs(R.string.meal_logger_correction_info, currentBgMgdl, targetBgMgdl, isfMgdl)
            }
        } else {
            binding.foodDoseCorrection.visibility = View.GONE
            binding.foodDoseBgInfo.visibility = View.GONE
        }
    }

    private fun addCurrentToMeal() {
        val product = currentProduct ?: run {
            Toast.makeText(context, R.string.meal_logger_select_food_first, Toast.LENGTH_SHORT).show()
            return
        }
        
        val servingSize = binding.servingSizeInput.text.toString().toDoubleOrNull() ?: 1.0
        val unitSelection = binding.quantityUnitSpinner.selectedItemPosition
        val quantityUnit = when (unitSelection) {
            1 -> "g"
            2 -> "oz"
            else -> "serving"
        }
        
        // Calculate the final nutrition for this component (already scaled)
        // MealComponent stores the TOTAL nutrition for the quantity, not per-unit
        // So we calculate once here and set quantity=1 to avoid double multiplication
        val nutrition = runCatching {
            require(servingSize.isFinite() && servingSize > 0) { "Enter a quantity greater than zero" }
            when (unitSelection) {
                1 -> calculateNutritionForGrams(product, servingSize)
                2 -> calculateNutritionForGrams(product, servingSize * 28.3495)
                else -> scaleNutrition(product.nutrition, servingSize)
            }
        }.getOrElse { showError(it.message ?: "Invalid quantity"); return }
        
        // Store component with quantity=1.0 since nutrition is already fully calculated
        val component = MealComponent(
            foodProduct = product,
            name = product.name,
            quantity = 1.0,  // Nutrition is already scaled, use 1.0 to avoid double multiplication in getTotalNutrition()
            quantityUnit = "${servingSize} ${quantityUnit}",  // Store display string for the original quantity
            nutrition = nutrition
        )
        
        if (editingComponentIndex != null && editingComponentIndex!! >= 0 && editingComponentIndex!! < mealComponents.size) {
            mealComponents[editingComponentIndex!!] = component
            editingComponentIndex = null
            binding.addToMealButton.text = rh.gs(R.string.meal_logger_add_to_meal)
            Toast.makeText(context, "Item updated", Toast.LENGTH_SHORT).show()
        } else {
            mealComponents.add(component)
            Toast.makeText(context, rh.gs(R.string.meal_logger_added_to_meal, product.name), Toast.LENGTH_SHORT).show()
        }

        updateMealCompositionDisplay()
    }

    private fun updateMealCompositionDisplay() {
        if (mealComponents.isEmpty()) {
            binding.mealCompositionSection.visibility = View.GONE
            binding.mealDoseSection.visibility = View.GONE
            return
        }
        
        binding.mealCompositionSection.visibility = View.VISIBLE
        
        // Calculate totals
        var totalCalories = 0.0
        var totalCarbs = 0.0
        var totalProtein = 0.0
        var totalFat = 0.0
        var totalFiber = 0.0
        
        mealComponents.forEach { component ->
            val componentNutrition = component.getTotalNutrition()
            totalCalories += componentNutrition.calories
            totalCarbs += componentNutrition.carbohydrate
            totalProtein += componentNutrition.protein
            totalFat += componentNutrition.totalFat
            totalFiber += componentNutrition.fiber ?: 0.0
        }
        
        mealComponentsAdapter?.submitList(mealComponents.toList())
        showMacroTiles(
            binding.mealMacroTiles,
            NutritionData(calories = totalCalories, carbohydrate = totalCarbs, protein = totalProtein, totalFat = totalFat)
        )
        
        val netCarbs = totalCarbs - totalFiber
        binding.mealTotalNetCarbs.text = rh.gs(R.string.meal_logger_net_carbs_value, netCarbs)
        binding.mealTotalNetCarbs.visibility = View.VISIBLE
        
        // Update inline dose suggestion for the composed meal
        updateInlineMealDose(totalCarbs, totalProtein, totalFiber)
    }
    
    /**
     * Update the inline dose suggestion displayed in the meal composition section
     */
    private fun updateInlineMealDose(totalCarbs: Double, totalProtein: Double, totalFiber: Double) {
        if (!sp.getBoolean("meal_logger_show_dose_estimates", false)) {
            binding.mealDoseSection.visibility = View.GONE
            return
        }
        val nutrition = NutritionData(
            calories = 0.0,
            carbohydrate = totalCarbs,
            protein = totalProtein,
            totalFat = 0.0,
            fiber = totalFiber
        )
        
        val mealEntry = MealEntry(
            name = "Composed Meal",
            servingSize = 1.0,
            nutrition = nutrition,
            source = MealSource.MANUAL
        )
        
        val doseResult = mealLoggerPlugin.getFullInsulinDoseResult(mealEntry)
        
        binding.mealDoseSection.visibility = View.VISIBLE
        binding.mealDoseOptionA.text = rh.gs(R.string.meal_logger_dose_option_a, doseResult.totalRegularDose)
        binding.mealDoseOptionB.text = rh.gs(R.string.meal_logger_dose_option_b, doseResult.totalRapidDose, doseResult.proteinRegular)
        
        // Show correction dose info if available
        if (doseResult.hasCorrectionData()) {
            val correctionDose = doseResult.correctionDose!!
            val currentBgMgdl = doseResult.currentBgMgdl!!
            val targetBgMgdl = doseResult.targetBgMgdl!!
            val isfMgdl = doseResult.isfMgdl!!
            
            binding.mealDoseCorrection.visibility = View.VISIBLE
            binding.mealDoseCorrection.text = rh.gs(R.string.meal_logger_correction_dose, correctionDose)
            
            // Set color based on correction direction
            val typedValue = android.util.TypedValue()
            when {
                correctionDose > 0.5 -> {
                    context?.theme?.resolveAttribute(com.google.android.material.R.attr.colorError, typedValue, true)
                    binding.mealDoseCorrection.setTextColor(typedValue.data)
                }
                correctionDose < -0.5 -> {
                    context?.theme?.resolveAttribute(androidx.appcompat.R.attr.colorPrimary, typedValue, true)
                    binding.mealDoseCorrection.setTextColor(typedValue.data)
                }
                else -> {
                    binding.mealDoseCorrection.setTextColor(android.graphics.Color.GRAY)
                }
            }
            
            // Show BG info
            binding.mealDoseBgInfo.visibility = View.VISIBLE
            binding.mealDoseBgInfo.text = if (mealLoggerPlugin.isUserUsingMmolL()) {
                val currentBgMmol = currentBgMgdl / 18.0
                val targetBgMmol = targetBgMgdl / 18.0
                val isfMmol = isfMgdl / 18.0
                rh.gs(R.string.meal_logger_correction_info_mmol, currentBgMmol, targetBgMmol, isfMmol)
            } else {
                rh.gs(R.string.meal_logger_correction_info, currentBgMgdl, targetBgMgdl, isfMgdl)
            }
        } else {
            binding.mealDoseCorrection.visibility = View.GONE
            binding.mealDoseBgInfo.visibility = View.GONE
        }
    }
    
    private fun cancelEditMode() {
        if (editingComponentIndex != null) {
            editingComponentIndex = null
            binding.addToMealButton.text = rh.gs(R.string.meal_logger_add_to_meal)
        }
    }

    private fun onMealComponentSelected(index: Int, component: MealComponent) {
        component.foodProduct?.let { product ->
            editingComponentIndex = index
            currentProduct = product
            displayFoodProduct(product)
            
            // Try to parse quantity and unit from quantityUnit string
            val parts = component.quantityUnit.split(" ")
            if (parts.isNotEmpty()) {
                val value = parts[0].toDoubleOrNull()
                if (value != null) {
                    binding.servingSizeInput.setText(value.toString())
                    // Try to match unit
                    val unitPart = if (parts.size > 1) parts[1] else ""
                    val selection = when {
                        unitPart.equals("g", ignoreCase = true) -> 1
                        unitPart.equals("oz", ignoreCase = true) -> 2
                        else -> 0
                    }
                    binding.quantityUnitSpinner.setSelection(selection)
                }
            }
            
            binding.addToMealButton.text = rh.gs(R.string.meal_logger_update_meal_item)
            Toast.makeText(context, "Editing ${component.name}", Toast.LENGTH_SHORT).show()
            scrollTo(binding.foodDetailsSection)
        }
    }

    private fun removeMealComponent(index: Int, component: MealComponent) {
        if (index >= 0 && index < mealComponents.size) {
            // If we're currently editing this component, cancel edit mode
            if (editingComponentIndex == index) {
                cancelEditMode()
            } else if (editingComponentIndex != null && editingComponentIndex!! > index) {
                // Adjust editing index if we removed an item before it
                editingComponentIndex = editingComponentIndex!! - 1
            }
            
            mealComponents.removeAt(index)
            updateMealCompositionDisplay()
            Toast.makeText(context, rh.gs(R.string.meal_logger_component_removed, component.name), Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * Log a single food item (from the food details section)
     */
    private fun logCurrentFood() {
        val product = currentProduct ?: run {
            Toast.makeText(context, R.string.meal_logger_no_food_selected, Toast.LENGTH_SHORT).show()
            return
        }
        
        val mealTimestamp = System.currentTimeMillis()
        val servingSize = binding.servingSizeInput.text.toString().toDoubleOrNull() ?: 1.0
        val unitSelection = binding.quantityUnitSpinner.selectedItemPosition
        
        // Calculate the final nutrition for this meal (already scaled)
        val scaledNutrition = runCatching {
            require(servingSize.isFinite() && servingSize > 0) { "Enter a quantity greater than zero" }
            when (unitSelection) {
                1 -> calculateNutritionForGrams(product, servingSize)
                2 -> calculateNutritionForGrams(product, servingSize * 28.3495)
                else -> scaleNutrition(product.nutrition, servingSize)
            }
        }.getOrElse { showError(it.message ?: "Invalid quantity"); return }
        
        val mealEntry = MealEntry(
            name = product.name,
            barcode = product.barcode,
            servingSize = 1.0,  // Nutrition is already scaled, use 1.0 to avoid double multiplication
            servingUnit = "${servingSize} ${binding.quantityUnitSpinner.selectedItem}",
            nutrition = scaledNutrition,
            source = if (product.barcode.isNotEmpty()) MealSource.BARCODE_SCAN else MealSource.SEARCH,
            notes = binding.notesInput.text.toString().ifEmpty { null },
            timestamp = mealTimestamp
        )
        
        showLogConfirmationDialog(mealEntry)
    }

    /**
     * Log a composed meal (from the meal composition section)
     */
    private fun logCurrentMeal() {
        if (mealComponents.isEmpty()) {
            Toast.makeText(context, R.string.meal_logger_no_components, Toast.LENGTH_SHORT).show()
            return
        }
        
        val mealTimestamp = System.currentTimeMillis()
        
        // Create composed meal
        val composition = MealComposition(
            name = binding.mealNameInput.text.toString().ifEmpty { 
                rh.gs(R.string.meal_logger_composed_meal) 
            },
            components = mealComponents.toList(),
            timestamp = mealTimestamp,
            notes = binding.notesInput.text.toString().ifBlank { null }
        )
        val mealEntry = composition.toMealEntry().copy(timestamp = mealTimestamp)
        
        showLogConfirmationDialog(mealEntry)
    }

    private fun showLogConfirmationDialog(mealEntry: MealEntry, isEditing: Boolean = false) {
        // Create custom view for dialog
        val scrollView = android.widget.ScrollView(context).apply {
            layoutParams = android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        
        val layout = android.widget.LinearLayout(context).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(50, 40, 50, 10)
        }
        scrollView.addView(layout)
        
        // Time selection row
        val timeLabel = android.widget.TextView(context).apply {
            text = rh.gs(R.string.meal_logger_time_label)
            setTypeface(null, android.graphics.Typeface.BOLD)
            textSize = 16f
        }
        
        val timeValue = android.widget.TextView(context).apply {
            text = rh.gs(R.string.meal_logger_time_now)
            textSize = 16f
            setPadding(0, 20, 0, 20)
            val typedValue = android.util.TypedValue()
            context.theme.resolveAttribute(androidx.appcompat.R.attr.colorPrimary, typedValue, true)
            setTextColor(typedValue.data)
        }
        
        layout.addView(timeLabel)
        layout.addView(timeValue)
        
        var selectedTime = mealEntry.timestamp
        
        // Update time display helper
        fun updateDialogTimeDisplay() {
            val isNow = Math.abs(selectedTime - System.currentTimeMillis()) < 60000 // Within a minute
            if (isNow) {
                timeValue.text = rh.gs(R.string.meal_logger_time_now)
            } else {
                timeValue.text = SimpleDateFormat("yyyy-MM-dd h:mm a", Locale.getDefault()).format(Date(selectedTime))
            }
        }
        
        timeValue.setOnClickListener {
            showDateTimePicker(selectedTime) { newTime ->
                selectedTime = newTime
                updateDialogTimeDisplay()
            }
        }

        // Divider
        layout.addView(android.view.View(context).apply {
            layoutParams = android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT, 2
            ).apply { setMargins(0, 30, 0, 30) }
            setBackgroundColor(android.graphics.Color.LTGRAY)
        })
        
        if (sp.getBoolean("meal_logger_show_dose_estimates", false)) {
        val doseResult = mealLoggerPlugin.getFullInsulinDoseResult(mealEntry)
        val suggestedRegular = doseResult.totalRegularDose
        val suggestedRapid = doseResult.totalRapidDose
        val suggestedProteinRegular = doseResult.proteinRegular

        // ===== ESTIMATED DOSE SECTION =====
        // Wrap in a clickable container for "tap for details"
        val doseContainer = android.widget.LinearLayout(context).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            isClickable = true
            isFocusable = true
            val outValue = android.util.TypedValue()
            context.theme.resolveAttribute(android.R.attr.selectableItemBackground, outValue, true)
            setBackgroundResource(outValue.resourceId)
        }
        
        val insulinSectionTitle = android.widget.TextView(context).apply {
            text = rh.gs(R.string.meal_logger_suggested_dose)
            setTypeface(null, android.graphics.Typeface.BOLD)
            textSize = 12f
        }
        doseContainer.addView(insulinSectionTitle)
        
        // Show both dose options (matching the inline estimated dose section style)
        val optionALabel = android.widget.TextView(context).apply {
            text = rh.gs(R.string.meal_logger_dose_option_a, suggestedRegular)
            textSize = 12f
            setPadding(0, 8, 0, 4)
            val typedValue = android.util.TypedValue()
            context.theme.resolveAttribute(androidx.appcompat.R.attr.colorPrimary, typedValue, true)
            setTextColor(typedValue.data)
        }
        doseContainer.addView(optionALabel)
        
        val optionBLabel = android.widget.TextView(context).apply {
            text = rh.gs(R.string.meal_logger_dose_option_b, suggestedRapid, suggestedProteinRegular)
            textSize = 12f
            setPadding(0, 0, 0, 12)
            val typedValue = android.util.TypedValue()
            context.theme.resolveAttribute(com.google.android.material.R.attr.colorSecondary, typedValue, true)
            setTextColor(typedValue.data)
        }
        doseContainer.addView(optionBLabel)
        
        // Add click handler to show dose calculation breakdown
        doseContainer.setOnClickListener {
            showDoseCalculationDialog(isMeal = mealComponents.isNotEmpty())
        }
        
        layout.addView(doseContainer)
        
        // ===== CORRECTION DOSE SECTION =====
        var includeCorrectionCheckbox: android.widget.CheckBox? = null
        var correctionDoseValue = 0.0
        
        if (doseResult.hasCorrectionData()) {
            correctionDoseValue = doseResult.correctionDose ?: 0.0
            val currentBgMgdl = doseResult.currentBgMgdl!!
            val targetBgMgdl = doseResult.targetBgMgdl!!
            val isfMgdl = doseResult.isfMgdl!!
            
            // Create correction section
            val correctionContainer = android.widget.LinearLayout(context).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                setPadding(0, 10, 0, 10)
            }
            
            // Correction info label
            val correctionInfoText = if (mealLoggerPlugin.isUserUsingMmolL()) {
                val currentBgMmol = currentBgMgdl / 18.0
                val targetBgMmol = targetBgMgdl / 18.0
                val isfMmol = isfMgdl / 18.0
                rh.gs(R.string.meal_logger_correction_info_mmol, currentBgMmol, targetBgMmol, isfMmol)
            } else {
                rh.gs(R.string.meal_logger_correction_info, currentBgMgdl, targetBgMgdl, isfMgdl)
            }
            
            val correctionInfoLabel = android.widget.TextView(context).apply {
                text = correctionInfoText
                textSize = 11f
                setTextColor(android.graphics.Color.GRAY)
            }
            correctionContainer.addView(correctionInfoLabel)
            
            // Correction dose display
            val correctionDoseLabel = android.widget.TextView(context).apply {
                text = rh.gs(R.string.meal_logger_correction_dose, correctionDoseValue)
                textSize = 13f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setPadding(0, 5, 0, 5)
                // Color based on whether adding or subtracting insulin
                val typedValue = android.util.TypedValue()
                when {
                    correctionDoseValue > 0.5 -> {
                        context.theme.resolveAttribute(com.google.android.material.R.attr.colorError, typedValue, true)
                        setTextColor(typedValue.data)
                    }
                    correctionDoseValue < -0.5 -> {
                        context.theme.resolveAttribute(androidx.appcompat.R.attr.colorPrimary, typedValue, true)
                        setTextColor(typedValue.data)
                    }
                    else -> {
                        setTextColor(android.graphics.Color.GRAY)
                    }
                }
            }
            correctionContainer.addView(correctionDoseLabel)
            
            // Status message
            val statusMessage = when {
                correctionDoseValue > 0.5 -> rh.gs(R.string.meal_logger_correction_above_target)
                correctionDoseValue < -0.5 -> rh.gs(R.string.meal_logger_correction_below_target)
                else -> rh.gs(R.string.meal_logger_correction_on_target)
            }
            val statusLabel = android.widget.TextView(context).apply {
                text = statusMessage
                textSize = 11f
                setTextColor(android.graphics.Color.GRAY)
            }
            correctionContainer.addView(statusLabel)
            
            // Include correction checkbox
            includeCorrectionCheckbox = android.widget.CheckBox(context).apply {
                text = rh.gs(R.string.meal_logger_include_correction)
                textSize = 13f
                isChecked = false // Default to not including correction (user must opt-in)
                setPadding(0, 10, 0, 5)
            }
            
            // Update dose labels when checkbox is toggled
            includeCorrectionCheckbox.setOnCheckedChangeListener { _, isChecked ->
                if (isChecked) {
                    val optionAWithCorrection = doseResult.getOptionAWithCorrection()
                    val optionBWithCorrection = doseResult.getOptionBWithCorrection()
                    optionALabel.text = rh.gs(R.string.meal_logger_dose_option_a_with_correction, optionAWithCorrection)
                    optionBLabel.text = rh.gs(R.string.meal_logger_dose_option_b_with_correction, optionBWithCorrection.first, optionBWithCorrection.second)
                } else {
                    optionALabel.text = rh.gs(R.string.meal_logger_dose_option_a, suggestedRegular)
                    optionBLabel.text = rh.gs(R.string.meal_logger_dose_option_b, suggestedRapid, suggestedProteinRegular)
                }
            }
            correctionContainer.addView(includeCorrectionCheckbox)
            
            layout.addView(correctionContainer)
        } else {
            // No BG data available - show info message
            val noBgLabel = android.widget.TextView(context).apply {
                text = rh.gs(R.string.meal_logger_no_bg_data)
                textSize = 11f
                setTextColor(android.graphics.Color.GRAY)
                setPadding(0, 5, 0, 10)
            }
            layout.addView(noBgLabel)
        }
        }
        
        // --- Regular Insulin ---
        val regularLayout = android.widget.LinearLayout(context).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(0, 10, 0, 10)
        }
        
        val regularLabel = android.widget.TextView(context).apply {
            text = "Regular Insulin"
            textSize = 14f
        }
        regularLayout.addView(regularLabel)
        
        val regularInputLayout = android.widget.LinearLayout(context).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        
        val regularInput = android.widget.EditText(context).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
            hint = rh.gs(R.string.meal_logger_insulin_units_hint)
            layoutParams = android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        regularInputLayout.addView(regularInput)
        
        val regularUnitsLabel = android.widget.TextView(context).apply {
            text = " U"
            textSize = 14f
        }
        regularInputLayout.addView(regularUnitsLabel)
        regularLayout.addView(regularInputLayout)
        
        // Regular insulin offset
        val regularOffsetLabel = android.widget.TextView(context).apply {
            text = rh.gs(R.string.meal_logger_insulin_offset_label)
            textSize = 12f
            setPadding(0, 10, 0, 5)
        }
        regularLayout.addView(regularOffsetLabel)
        
        val regularOffsetLayout = android.widget.LinearLayout(context).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        
        val regularOffsetInput = android.widget.EditText(context).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            hint = "0"
            setText("0")
            layoutParams = android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            filters = arrayOf(android.text.InputFilter { source, start, end, dest, dstart, dend ->
                try {
                    val result = dest.toString().substring(0, dstart) + source.toString() + dest.toString().substring(dend)
                    if (result.isEmpty()) return@InputFilter null
                    val value = result.toInt()
                    if (value in 0..45) null else ""
                } catch (e: NumberFormatException) {
                    ""
                }
            })
        }
        regularOffsetLayout.addView(regularOffsetInput)
        
        val regularOffsetUnits = android.widget.TextView(context).apply {
            text = " ${rh.gs(R.string.meal_logger_minutes_before_meal)}"
            textSize = 12f
        }
        regularOffsetLayout.addView(regularOffsetUnits)
        regularLayout.addView(regularOffsetLayout)
        
        val legacyInjectionFields = sp.getBoolean("meal_logger_legacy_injection_fields", false)
        if (legacyInjectionFields) layout.addView(regularLayout)
        
        // --- Lyumjev (Rapid) ---
        val rapidLayout = android.widget.LinearLayout(context).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(0, 20, 0, 10)
        }
        
        val rapidLabel = android.widget.TextView(context).apply {
            text = rh.gs(R.string.meal_logger_insulin_lyumjev)
            textSize = 14f
        }
        rapidLayout.addView(rapidLabel)
        
        val rapidInputLayout = android.widget.LinearLayout(context).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        
        val rapidInput = android.widget.EditText(context).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
            hint = rh.gs(R.string.meal_logger_insulin_units_hint)
            layoutParams = android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        rapidInputLayout.addView(rapidInput)
        
        val rapidUnitsLabel = android.widget.TextView(context).apply {
            text = " U"
            textSize = 14f
        }
        rapidInputLayout.addView(rapidUnitsLabel)
        rapidLayout.addView(rapidInputLayout)
        
        // Rapid insulin offset
        val rapidOffsetLabel = android.widget.TextView(context).apply {
            text = rh.gs(R.string.meal_logger_insulin_offset_label)
            textSize = 12f
            setPadding(0, 10, 0, 5)
        }
        rapidLayout.addView(rapidOffsetLabel)
        
        val rapidOffsetLayout = android.widget.LinearLayout(context).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        
        val rapidOffsetInput = android.widget.EditText(context).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            hint = "0"
            setText("0")
            layoutParams = android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            filters = arrayOf(android.text.InputFilter { source, start, end, dest, dstart, dend ->
                try {
                    val result = dest.toString().substring(0, dstart) + source.toString() + dest.toString().substring(dend)
                    if (result.isEmpty()) return@InputFilter null
                    val value = result.toInt()
                    if (value in 0..45) null else ""
                } catch (e: NumberFormatException) {
                    ""
                }
            })
        }
        rapidOffsetLayout.addView(rapidOffsetInput)
        
        val rapidOffsetUnits = android.widget.TextView(context).apply {
            text = " ${rh.gs(R.string.meal_logger_minutes_before_meal)}"
            textSize = 12f
        }
        rapidOffsetLayout.addView(rapidOffsetUnits)
        rapidLayout.addView(rapidOffsetLayout)
        
        if (legacyInjectionFields) layout.addView(rapidLayout)
        
        // Timer checkbox (for negative offsets)
        val timerCheckbox = android.widget.CheckBox(context).apply {
            text = rh.gs(R.string.meal_logger_insulin_start_timer)
            isChecked = false
            setPadding(0, 20, 0, 0)
        }
        if (legacyInjectionFields) layout.addView(timerCheckbox)
        
        // Prefill existing insulin entries if editing
        if (isEditing && !mealEntry.insulinEntries.isNullOrEmpty()) {
            mealEntry.insulinEntries.forEach { entry ->
                when (entry.insulinType) {
                    "Regular Insulin", "Humulin R" -> {
                        regularInput.setText(String.format(Locale.US, "%.1f", entry.units))
                        // Convert stored negative offset to positive display value
                        regularOffsetInput.setText(kotlin.math.abs(entry.timeOffsetMinutes).toString())
                    }
                    "Lyumjev" -> {
                        rapidInput.setText(String.format(Locale.US, "%.1f", entry.units))
                        // Convert stored negative offset to positive display value
                        rapidOffsetInput.setText(kotlin.math.abs(entry.timeOffsetMinutes).toString())
                    }
                }
            }
        }
        
        val dialogTitle = if (isEditing) {
            rh.gs(R.string.meal_logger_edit_meal_title)
        } else {
            rh.gs(R.string.meal_logger_log_confirm_title, mealEntry.name)
        }
        
        val positiveButtonText = if (isEditing) {
            R.string.meal_logger_update_meal
        } else {
            R.string.meal_logger_log_now
        }
        
        AlertDialog.Builder(requireContext())
            .setTitle(dialogTitle)
            .setView(scrollView)
            .setPositiveButton(positiveButtonText) { _, _ ->
                // Build insulin entries
                val insulinEntries = mutableListOf<InsulinEntry>()
                
                val regularUnits = regularInput.text.toString().toDoubleOrNull() ?: 0.0
                if (regularUnits > 0) {
                    // User enters positive number (e.g., 15), we negate it to get offset (-15)
                    val regularOffsetRaw = regularOffsetInput.text.toString().toIntOrNull()?.coerceIn(0, 45) ?: 0
                    val regularOffset = if (regularOffsetRaw > 0) -regularOffsetRaw else 0
                    insulinEntries.add(InsulinEntry(
                        insulinType = "Regular Insulin",
                        units = regularUnits,
                        timeOffsetMinutes = regularOffset,
                        timestamp = selectedTime + (regularOffset * 60 * 1000),
                        isManualRecord = true
                    ))
                }
                
                val rapidUnits = rapidInput.text.toString().toDoubleOrNull() ?: 0.0
                if (rapidUnits > 0) {
                    // User enters positive number (e.g., 15), we negate it to get offset (-15)
                    val rapidOffsetRaw = rapidOffsetInput.text.toString().toIntOrNull()?.coerceIn(0, 45) ?: 0
                    val rapidOffset = if (rapidOffsetRaw > 0) -rapidOffsetRaw else 0
                    insulinEntries.add(InsulinEntry(
                        insulinType = "Lyumjev",
                        units = rapidUnits,
                        timeOffsetMinutes = rapidOffset,
                        timestamp = selectedTime + (rapidOffset * 60 * 1000),
                        isManualRecord = true
                    ))
                }
                
                val finalMealEntry = mealEntry.copy(
                    timestamp = selectedTime,
                    insulinEntries = if (legacyInjectionFields) insulinEntries.ifEmpty { null } else mealEntry.insulinEntries
                )
                
                // Start timers if checkbox is checked - check offset fields directly
                val shouldStartTimer = legacyInjectionFields && timerCheckbox.isChecked
                
                // Get offsets directly from input fields (not just from insulin entries)
                val regularOffsetForTimer = regularOffsetInput.text.toString().toIntOrNull()?.coerceIn(0, 45) ?: 0
                val rapidOffsetForTimer = rapidOffsetInput.text.toString().toIntOrNull()?.coerceIn(0, 45) ?: 0
                
                // Collect unique positive offset values (these represent minutes before meal)
                val offsetsToStart = listOf(
                    regularOffsetForTimer to "Regular Insulin",
                    rapidOffsetForTimer to "Lyumjev"
                ).filter { it.first > 0 }
                 .groupBy { it.first }
                 .map { (offset, pairs) -> offset to pairs.map { it.second }.joinToString(", ") }
                 .sortedByDescending { it.first } // Start with LONGEST offset first (for system timer)
                
                aapsLogger.info(LTag.MEALLOGGER, "Timer check: shouldStartTimer=$shouldStartTimer, offsetsToStart=$offsetsToStart, regularOffset=$regularOffsetForTimer, rapidOffset=$rapidOffsetForTimer")
                
                if (shouldStartTimer && offsetsToStart.isNotEmpty()) {
                    // Start each timer with a delay to let Clock app process each one
                    offsetsToStart.forEachIndexed { index, (offset, insulinTypes) ->
                        aapsLogger.info(LTag.MEALLOGGER, "Starting insulin timer for $offset minutes ($insulinTypes), index=$index")
                        // Delay subsequent timers to let Clock app create each one
                        timerHandler.postDelayed({
                            startInsulinTimer(offset, insulinTypes)
                        }, index * 1500L) // 1.5 second delay between each timer
                    }
                } else if (shouldStartTimer) {
                    Toast.makeText(context, "Timer not started - set a pre-bolus time > 0", Toast.LENGTH_SHORT).show()
                }
                
                if (isEditing) {
                    performUpdateMeal(finalMealEntry)
                } else {
                    performLogMeal(finalMealEntry)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
    
    private val timerHandler = android.os.Handler(android.os.Looper.getMainLooper())
    
    private fun startInsulinTimer(minutesUntilMeal: Int, insulinTypes: String = "Insulin") {
        // Try to start the system timer app (Clock app supports multiple timers)
        val timerStarted = tryStartSystemTimer(minutesUntilMeal, insulinTypes)
        
        if (!timerStarted) {
            // Fallback: Schedule a system alarm notification
            scheduleTimerAlarm(minutesUntilMeal, insulinTypes)
        }
    }
    
    /**
     * Try to start the system Clock/Timer app with a countdown timer
     * Returns true if successfully launched
     */
    private fun tryStartSystemTimer(minutes: Int, insulinTypes: String = "Insulin"): Boolean {
        aapsLogger.info(LTag.MEALLOGGER, "Attempting to start system timer for $minutes minutes ($insulinTypes)")
        
        try {
            // Use the standard Timer intent (Android 4.4+)
            val timerIntent = Intent(android.provider.AlarmClock.ACTION_SET_TIMER).apply {
                putExtra(android.provider.AlarmClock.EXTRA_LENGTH, minutes * 60) // seconds
                putExtra(android.provider.AlarmClock.EXTRA_MESSAGE, "Time to eat! $insulinTypes taken $minutes min ago")
                putExtra(android.provider.AlarmClock.EXTRA_SKIP_UI, false) // Show the timer UI
            }
            
            // Try to start directly - don't rely on resolveActivity which has issues on Android 11+
            startActivity(timerIntent)
            Toast.makeText(context, "$insulinTypes: Timer set for $minutes minutes", Toast.LENGTH_SHORT).show()
            aapsLogger.info(LTag.MEALLOGGER, "System timer launched successfully for $insulinTypes")
            return true
        } catch (e: android.content.ActivityNotFoundException) {
            aapsLogger.warn(LTag.MEALLOGGER, "No timer app found on device", e)
            Toast.makeText(context, "No timer app found - using notification alarm instead", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            aapsLogger.error(LTag.MEALLOGGER, "Failed to start system timer", e)
            Toast.makeText(context, "Could not start timer: ${e.message}", Toast.LENGTH_LONG).show()
        }
        
        return false
    }
    
    /**
     * Schedule a system alarm/notification as fallback
     */
    private fun scheduleTimerAlarm(minutes: Int, insulinTypes: String = "Insulin") {
        try {
            val alarmManager = requireContext().getSystemService(android.content.Context.ALARM_SERVICE) as? android.app.AlarmManager
            
            // Create an intent for the alarm
            val intent = Intent(requireContext(), InsulinTimerReceiver::class.java).apply {
                putExtra("minutes", minutes)
                putExtra("insulinTypes", insulinTypes)
                action = "app.aaps.INSULIN_TIMER_ALARM"
            }
            
            // Use unique request code for each timer duration to allow multiple alarms
            val requestCode = INSULIN_TIMER_REQUEST_CODE + minutes
            
            val pendingIntent = android.app.PendingIntent.getBroadcast(
                requireContext(),
                requestCode,
                intent,
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
            )
            
            val triggerTime = System.currentTimeMillis() + (minutes * 60 * 1000)
            
            // Use setExactAndAllowWhileIdle for reliable delivery
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
                alarmManager?.setExactAndAllowWhileIdle(
                    android.app.AlarmManager.RTC_WAKEUP,
                    triggerTime,
                    pendingIntent
                )
            } else {
                alarmManager?.setExact(
                    android.app.AlarmManager.RTC_WAKEUP,
                    triggerTime,
                    pendingIntent
                )
            }
            
            Toast.makeText(context, "$insulinTypes: Alarm set for $minutes minutes", Toast.LENGTH_LONG).show()
            aapsLogger.info(LTag.MEALLOGGER, "Insulin timer alarm scheduled for $minutes minutes ($insulinTypes)")
            
        } catch (e: Exception) {
            aapsLogger.error(LTag.MEALLOGGER, "Failed to schedule timer alarm", e)
            Toast.makeText(context, "Could not set timer alarm: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }
    
    companion object {
        private const val INSULIN_TIMER_REQUEST_CODE = 12345
        private const val SAVED_PAGE_SIZE = 8
        private const val RESULTS_PAGE_SIZE = 20
    }
    
    private fun performUpdateMeal(mealEntry: MealEntry) {
        showStatus(rh.gs(R.string.meal_logger_logging_meal))
        
        mealLoggerPlugin.updateMeal(mealEntry) { success, error ->
            if (_binding == null || !isAdded) return@updateMeal
            if (success) {
                Toast.makeText(context, rh.gs(R.string.meal_logger_meal_updated), Toast.LENGTH_SHORT).show()
                updateRecentMealsDisplay()
            } else {
                showError(error ?: rh.gs(R.string.meal_logger_meal_update_error, "Unknown error"))
            }
        }
    }

    private fun performLogMeal(mealEntry: MealEntry) {
        showStatus(rh.gs(R.string.meal_logger_logging_meal))
        
        mealLoggerPlugin.logMeal(mealEntry) { success, error ->
            if (_binding == null || !isAdded) return@logMeal
            if (success) {
                clearCurrentMeal()
            } else {
                showError(error ?: "Failed to log meal")
            }
        }
    }

    private fun loadMealIntoUI(meal: MealEntry) {
        currentMealId = meal.id
        mealComponents.clear()
        
        if (!meal.components.isNullOrEmpty()) {
            mealComponents.addAll(meal.components)
        } else {
            // Single item favorite, convert to component for editing
            val component = MealComponent(
                name = meal.name,
                nutrition = meal.nutrition,
                quantity = 1.0,
                quantityUnit = "serving" // Assuming stored as single portion
            )
            mealComponents.add(component)
        }
        
        binding.mealNameInput.setText(meal.name)
        updateMealCompositionDisplay()
        Toast.makeText(context, rh.gs(R.string.meal_logger_favorite_loaded), Toast.LENGTH_SHORT).show()
    }

    private fun saveCurrentMealToFavorites() {
        if (mealComponents.isEmpty()) {
            Toast.makeText(context, R.string.meal_logger_no_components, Toast.LENGTH_SHORT).show()
            return
        }

        val name = binding.mealNameInput.text.toString().ifEmpty { 
             rh.gs(R.string.meal_logger_composed_meal) 
        }
        
        // Update existing favorite if ID matches, otherwise create new
        val idToUse = currentMealId ?: java.util.UUID.randomUUID().toString()
        
        val composition = MealComposition(
            id = idToUse,
            name = name,
            components = mealComponents.toList(),
            timestamp = System.currentTimeMillis()
        )
        
        val mealEntry = composition.toMealEntry().copy(
            source = MealSource.FAVORITE
        )
        
        mealLoggerPlugin.addMealToFavorites(mealEntry)
        currentMealId = idToUse // Track this ID for future saves
        
        Toast.makeText(context, R.string.meal_logger_template_saved, Toast.LENGTH_SHORT).show()
    }

    private fun clearCurrentMeal() {
        currentProduct = null
        mealComponents.clear()
        editingComponentIndex = null
        currentMealId = null
        binding.addToMealButton.text = rh.gs(R.string.meal_logger_add_to_meal)
        
        binding.apply {
            foodDetailsSection.visibility = View.GONE
            mealCompositionSection.visibility = View.GONE
            searchResultsSection.visibility = View.GONE
            searchInput.text?.clear()
            mealNameInput.text?.clear()
            notesInput.text?.clear()
            servingSizeInput.setText("1.0")
            // Hide inline dose sections
            foodDoseSection.visibility = View.GONE
            mealDoseSection.visibility = View.GONE
            // Keep AI dose section visible to show the suggestion after logging
            // It will be cleared on the next meal log
        }
    }

    private fun onMealLogged(mealEntry: MealEntry, insulinDose: InsulinDoseResult?) {
        showStatus(rh.gs(R.string.meal_logger_meal_logged_success))
        
        insulinDose?.let { showInsulinDoseResult(it) }
    }

    private fun updateFavorites() {
        refreshSavedList()
    }
    
    private fun updateRecentMealsDisplay(@Suppress("UNUSED_PARAMETER") meals: List<MealEntry>? = null) {
        refreshSavedList()
    }
    
    private fun onRecentMealSelected(meal: MealEntry) {
        showLogConfirmationDialog(meal.copy(
            id = java.util.UUID.randomUUID().toString(),
            timestamp = System.currentTimeMillis(),
            insulinEntries = null
        ))
    }
    
    private fun onEditRecentMeal(meal: MealEntry) {
        // Show edit dialog for the meal
        showLogConfirmationDialog(meal, isEditing = true)
    }

    private fun onFavoriteMealSelected(meal: MealEntry) {
        showLogConfirmationDialog(meal.copy(
            id = java.util.UUID.randomUUID().toString(),
            timestamp = System.currentTimeMillis(),
            insulinEntries = null
        ))
    }

    private fun onEditFavoriteMealSelected(meal: MealEntry) {
        // Load into main UI for editing
        loadMealIntoUI(meal)
    }
    
    private fun onFavoriteFoodSelected(food: FoodProduct) {
        cancelEditMode()
        // Load the favorite food into the current selection
        currentProduct = food
        displayFoodProduct(food)
        showStatus(rh.gs(R.string.meal_logger_favorite_loaded))
        scrollTo(binding.foodDetailsSection)
    }
    
    private fun toggleFoodFavorite(food: FoodProduct) {
        val isFavorite = mealLoggerPlugin.toggleFoodFavorite(food)
        val message = if (isFavorite) {
            rh.gs(R.string.meal_logger_added_to_favorites, food.name)
        } else {
            rh.gs(R.string.meal_logger_removed_from_favorites, food.name)
        }
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        
        // Update the button if this is the currently displayed product
        if (currentProduct?.barcode == food.barcode) {
            binding.foodDetailFavoriteButton.setImageResource(
                if (isFavorite) R.drawable.ic_favorite_filled else R.drawable.ic_favorite_outline
            )
            binding.foodDetailFavoriteButton.contentDescription = rh.gs(
                if (isFavorite) R.string.meal_logger_remove_favorite_named else R.string.meal_logger_add_favorite_named, food.name
            )
        }
    }
    
    private fun removeMealFromFavorites(meal: MealEntry) {
        mealLoggerPlugin.removeMealFromFavorites(meal.id)
        Toast.makeText(context, rh.gs(R.string.meal_logger_removed_from_favorites, meal.name), Toast.LENGTH_SHORT).show()
    }
    
    private fun removeFoodFromFavorites(food: FoodProduct) {
        mealLoggerPlugin.removeFoodFromFavorites(food.barcode)
        Toast.makeText(context, rh.gs(R.string.meal_logger_removed_from_favorites, food.name), Toast.LENGTH_SHORT).show()
    }
    
    private fun showCreateCustomFoodDialog() {
        val dialog = CustomFoodDialog(
            context = requireContext(),
            onFoodCreated = { food ->
                mealLoggerPlugin.saveCustomFood(food)
                Toast.makeText(context, rh.gs(R.string.meal_logger_custom_food_created, food.name), Toast.LENGTH_SHORT).show()
                // Optionally select the newly created food
                currentProduct = food
                displayFoodProduct(food)
            }
        )
        dialog.show()
    }
    
    private fun showEditCustomFoodDialog(food: FoodProduct) {
        val dialog = CustomFoodDialog(
            context = requireContext(),
            onFoodCreated = { updatedFood ->
                mealLoggerPlugin.saveCustomFood(updatedFood)
                Toast.makeText(context, rh.gs(R.string.meal_logger_custom_food_created, updatedFood.name), Toast.LENGTH_SHORT).show()
            },
            existingFood = food
        )
        dialog.show()
    }
    
    private fun onCustomFoodSelected(food: FoodProduct) {
        cancelEditMode()
        currentProduct = food
        displayFoodProduct(food)
        showStatus(rh.gs(R.string.meal_logger_favorite_loaded))
        scrollTo(binding.foodDetailsSection)
    }
    
    private fun removeCustomFood(food: FoodProduct) {
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.meal_logger_delete_custom_title)
            .setMessage(rh.gs(R.string.meal_logger_delete_custom_message, food.name))
            .setPositiveButton(R.string.meal_logger_delete) { _, _ ->
                mealLoggerPlugin.removeCustomFood(food.barcode)
                Toast.makeText(context, rh.gs(R.string.meal_logger_custom_food_deleted, food.name), Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
    
    /** Records one 4 g glucose tablet as a journal-only low treatment (not AAPS carbs). */
    private fun logQuickGlucoseTablet() {
        val entry = JSONObject().put("carbsGrams", 4).put("product", "Lift glucose tablet")
            .put("reason", "unknown").put("quick", true)
        mealLoggerPlugin.saveJournalEvent(JournalValidation.TYPE_LOW_TREATMENT, System.currentTimeMillis(), entry) { saved ->
            if (_binding == null || !isAdded) return@saveJournalEvent
            saved.onSuccess { Toast.makeText(context, rh.gs(R.string.meal_logger_glucose_logged), Toast.LENGTH_SHORT).show() }
                .onFailure { showError(it.message ?: "Failed to record glucose tablet") }
        }
    }

    /**
     * Show a dialog explaining the dose calculation with full mathematical breakdown
     */
    private fun showDoseCalculationDialog(product: FoodProduct? = null, isMeal: Boolean = false) {
        val mealEntry = if (isMeal && mealComponents.isNotEmpty()) {
            // Build from meal components
            var totalCalories = 0.0
            var totalCarbs = 0.0
            var totalProtein = 0.0
            var totalFat = 0.0
            var totalFiber = 0.0
            
            mealComponents.forEach { component ->
                val componentNutrition = component.getTotalNutrition()
                totalCalories += componentNutrition.calories
                totalCarbs += componentNutrition.carbohydrate
                totalProtein += componentNutrition.protein
                totalFat += componentNutrition.totalFat
                totalFiber += componentNutrition.fiber ?: 0.0
            }
            
            val nutrition = NutritionData(
                calories = totalCalories,
                carbohydrate = totalCarbs,
                protein = totalProtein,
                totalFat = totalFat,
                fiber = totalFiber
            )
            
            MealEntry(
                name = binding.mealNameInput.text.toString().ifEmpty { "Composed Meal" },
                servingSize = 1.0,
                nutrition = nutrition,
                source = MealSource.MANUAL
            )
        } else if (product != null) {
            // Build from single food product
            val servingSize = binding.servingSizeInput.text.toString().toDoubleOrNull() ?: 1.0
            val unitSelection = binding.quantityUnitSpinner.selectedItemPosition
            
            val scaledNutrition = when (unitSelection) {
                1 -> calculateNutritionForGrams(product, servingSize)
                2 -> calculateNutritionForGrams(product, servingSize * 28.3495)
                else -> scaleNutrition(product.nutrition, servingSize)
            }
            
            MealEntry(
                name = product.name,
                servingSize = 1.0,
                nutrition = scaledNutrition,
                source = MealSource.MANUAL
            )
        } else {
            return
        }
        
        // Get the calculation values from the plugin
        val adjustedNutrition = mealEntry.getAdjustedNutrition()
        val netCarbs = adjustedNutrition.getNetCarbs()
        val protein = adjustedNutrition.protein
        val fiber = adjustedNutrition.fiber ?: 0.0
        
        // Get user weight factor
        val weightLbs = sp.getDouble("user_weight_lbs", 140.0)
        val weightFactor = weightLbs / 140.0
        
        // Calculate individual components
        val proteinRegular = (protein / 9.0) * weightFactor
        val carbsRegular = (netCarbs / 8.0) * weightFactor
        val carbsRapid = carbsRegular * 0.66
        val totalRegularDose = proteinRegular + carbsRegular
        
        // Build the calculation breakdown message
        val message = StringBuilder()
        message.append("📊 Calculation Breakdown\n\n")
        message.append("Input Values:\n")
        message.append("  • Total Carbs: ${String.format(Locale.US, "%.1f", adjustedNutrition.carbohydrate)}g\n")
        message.append("  • Fiber: ${String.format(Locale.US, "%.1f", fiber)}g\n")
        message.append("  • Net Carbs: ${String.format(Locale.US, "%.1f", netCarbs)}g\n")
        message.append("  • Protein: ${String.format(Locale.US, "%.1f", protein)}g\n")
        message.append("  • Weight Factor: ${String.format(Locale.US, "%.2f", weightFactor)} (${weightLbs.toInt()} lbs / 140)\n\n")
        
        message.append("Formulas:\n")
        message.append("  • Protein_Regular = (P / 9) × Weight_Factor\n")
        message.append("  • Carb_Regular = (Net_Carbs / 8) × Weight_Factor\n")
        message.append("  • Carb_Rapid = Carb_Regular × 0.66\n\n")
        
        message.append("Calculations:\n")
        message.append("  • Protein_Regular = (${String.format(Locale.US, "%.1f", protein)} / 9) × ${String.format(Locale.US, "%.2f", weightFactor)} = ${String.format(Locale.US, "%.2f", proteinRegular)} U\n")
        message.append("  • Carb_Regular = (${String.format(Locale.US, "%.1f", netCarbs)} / 8) × ${String.format(Locale.US, "%.2f", weightFactor)} = ${String.format(Locale.US, "%.2f", carbsRegular)} U\n")
        message.append("  • Carb_Rapid = ${String.format(Locale.US, "%.2f", carbsRegular)} × 0.66 = ${String.format(Locale.US, "%.2f", carbsRapid)} U\n\n")
        
        message.append("━━━━━━━━━━━━━━━━━━━━━━━━━━━\n")
        message.append("Option A (All Regular Insulin):\n")
        message.append("  ${String.format(Locale.US, "%.2f", proteinRegular)} + ${String.format(Locale.US, "%.2f", carbsRegular)} = ${String.format(Locale.US, "%.1f", totalRegularDose)} U\n\n")
        
        message.append("Option B (Lyumjev + Regular Insulin):\n")
        message.append("  Lyumjev: ${String.format(Locale.US, "%.1f", carbsRapid)} U (carbs)\n")
        message.append("  Regular Insulin: ${String.format(Locale.US, "%.1f", proteinRegular)} U (protein)\n")
        
        AlertDialog.Builder(requireContext())
            .setTitle(rh.gs(R.string.meal_logger_dose_calculation_title))
            .setMessage(message.toString())
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }
    
    /**
     * Request AI dose suggestion preview for currently selected food/meal without logging.
     */
    private fun getAISuggestionPreview() {
        if (mealComponents.isEmpty() && currentProduct == null) {
            Toast.makeText(context, R.string.meal_logger_no_food_selected, Toast.LENGTH_SHORT).show()
            return
        }
        
        // Build a MealEntry from current selection
        val mealEntry = if (mealComponents.isNotEmpty()) {
            val name = binding.mealNameInput.text.toString().ifEmpty { 
                rh.gs(R.string.meal_logger_composed_meal) 
            }
            MealComposition(
                name = name,
                components = mealComponents.toList(),
                timestamp = System.currentTimeMillis()
            ).toMealEntry()
        } else {
            // Single food item - apply the same scaling logic based on quantity and unit
            val product = currentProduct!!
            val servingSize = binding.servingSizeInput.text.toString().toDoubleOrNull() ?: 1.0
            val unitSelection = binding.quantityUnitSpinner.selectedItemPosition
            
            val scaledNutrition = runCatching {
                require(servingSize.isFinite() && servingSize > 0) { "Enter a quantity greater than zero" }
                when (unitSelection) {
                    1 -> calculateNutritionForGrams(product, servingSize)
                    2 -> calculateNutritionForGrams(product, servingSize * 28.3495)
                    else -> scaleNutrition(product.nutrition, servingSize)
                }
            }.getOrElse { showError(it.message ?: "Invalid quantity"); return }
            
            MealEntry(
                name = product.name,
                barcode = product.barcode,
                servingSize = 1.0,  // Nutrition already scaled
                servingUnit = "${servingSize} ${binding.quantityUnitSpinner.selectedItem}",
                nutrition = scaledNutrition,
                source = if (product.barcode.isNotEmpty()) MealSource.BARCODE_SCAN else MealSource.SEARCH,
                notes = binding.notesInput.text.toString().ifEmpty { null },
                timestamp = System.currentTimeMillis()
            )
        }
        
        // Show dialog for additional context
        showAIContextDialog(mealEntry)
    }
    
    /**
     * Show dialog to collect additional context before requesting AI suggestion
     */
    private fun showAIContextDialog(mealEntry: MealEntry) {
        val layout = android.widget.LinearLayout(context).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(50, 30, 50, 10)
        }
        
        // Meal summary
        val adjustedNutrition = mealEntry.getAdjustedNutrition()
        val summaryText = android.widget.TextView(context).apply {
            text = "${mealEntry.name}\n${adjustedNutrition.calories.toInt()} cal, ${adjustedNutrition.carbohydrate.toInt()}g carbs"
            textSize = 14f
            setPadding(0, 0, 0, 20)
        }
        layout.addView(summaryText)
        
        // Context label
        val contextLabel = android.widget.TextView(context).apply {
            text = rh.gs(R.string.meal_logger_ai_context_label)
            textSize = 14f
            setPadding(0, 0, 0, 8)
        }
        layout.addView(contextLabel)
        
        // Context input
        val contextInput = android.widget.EditText(context).apply {
            hint = rh.gs(R.string.meal_logger_ai_context_hint)
            textSize = 14f
            minLines = 2
            maxLines = 4
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        layout.addView(contextInput)
        
        // Preview note
        val previewNote = android.widget.TextView(context).apply {
            text = rh.gs(R.string.meal_logger_ai_preview_note)
            textSize = 12f
            setTextColor(android.graphics.Color.parseColor("#888888"))
            setPadding(0, 16, 0, 0)
        }
        layout.addView(previewNote)
        
        AlertDialog.Builder(requireContext())
            .setTitle(rh.gs(R.string.meal_logger_ai_suggestion_title))
            .setView(layout)
            .setPositiveButton(rh.gs(R.string.meal_logger_get_ai_suggestion)) { _, _ ->
                val additionalContext = contextInput.text.toString().ifBlank { null }
                
                // Show loading state
                showAIDoseLoading()
                
                // Request AI suggestion without logging the meal
                mealLoggerPlugin.requestAIDoseSuggestionPreview(mealEntry, additionalContext)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showInsulinDoseResult(result: InsulinDoseResult) {
        // Dose is now shown inline in food_dose_section and meal_dose_section
        // This function is kept for compatibility with EventInsulinDoseCalculated
        aapsLogger.debug(LTag.MEALLOGGER, "Insulin dose calculated: Option A=${result.totalRegularDose}, Option B=${result.totalRapidDose}+${result.proteinRegular}")
    }

    private fun showError(message: String) {
        showStatus(rh.gs(R.string.meal_logger_error, message), isError = true)
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    }

    override fun onResume() {
        super.onResume()
        // Update AI suggestion button visibility based on current preference
        val aiSuggestionsEnabled = sp.getBoolean("meal_logger_ai_suggestion_enabled", false)
        binding.getAiSuggestionButton.visibility = if (aiSuggestionsEnabled) View.VISIBLE else View.GONE
    }

    override fun onDestroyView() {
        disposable.clear()
        _binding = null
        super.onDestroyView()
    }

    // ========== Adapter Classes ==========
    // ========== Adapter Classes ==========

    /** Views of the shared row layout used by every list on this screen. */
    private class FoodRow(val view: View) {
        val title: android.widget.TextView = view.findViewById(R.id.row_title)
        val subtitle: android.widget.TextView = view.findViewById(R.id.row_subtitle)
        val macros: android.widget.TextView = view.findViewById(R.id.row_macros)
        val meta: android.widget.TextView = view.findViewById(R.id.row_meta)
        val primary: android.widget.ImageButton = view.findViewById(R.id.row_action_primary)
        val secondary: android.widget.ImageButton = view.findViewById(R.id.row_action_secondary)

        fun setText(target: android.widget.TextView, text: String?) {
            target.text = text.orEmpty()
            target.visibility = if (text.isNullOrBlank()) View.GONE else View.VISIBLE
        }

        fun setAction(button: android.widget.ImageButton, icon: Int?, description: String? = null, onClick: (() -> Unit)? = null) {
            if (icon == null || onClick == null) {
                button.visibility = View.GONE
                button.setOnClickListener(null)
                return
            }
            button.visibility = View.VISIBLE
            button.setImageResource(icon)
            button.contentDescription = description
            button.setOnClickListener { onClick() }
        }
    }

    private fun inflateRow(parent: ViewGroup): View =
        LayoutInflater.from(parent.context).inflate(R.layout.item_food_row, parent, false)

    private fun FoodRow.bindMacros(nutrition: NutritionData) {
        macros.text = macroLine(nutrition)
        macros.contentDescription = macroDescription(nutrition)
    }

    inner class FoodSearchAdapter(
        private val onItemClicked: (FoodProduct) -> Unit,
        private val onFavoriteClicked: (FoodProduct) -> Unit,
        private val isFavorited: (String) -> Boolean
    ) : RecyclerView.Adapter<FoodSearchAdapter.ViewHolder>() {

        private var items: List<FoodProduct> = emptyList()

        fun submitList(list: List<FoodProduct>) {
            items = list
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = ViewHolder(inflateRow(parent))
        override fun onBindViewHolder(holder: ViewHolder, position: Int) = holder.bind(items[position])
        override fun getItemCount() = items.size

        inner class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
            private val row = FoodRow(itemView)

            fun bind(product: FoodProduct) {
                row.title.text = product.name
                row.setText(row.subtitle, listOfNotNull(product.brand, product.dataSource?.label, basisLabel(product)).joinToString(" · "))
                row.bindMacros(product.nutrition)
                row.setText(row.meta, null)
                row.setAction(row.primary, null)
                val isFav = isFavorited(product.barcode)
                row.setAction(
                    row.secondary,
                    if (isFav) R.drawable.ic_favorite_filled else R.drawable.ic_favorite_outline,
                    rh.gs(if (isFav) R.string.meal_logger_remove_favorite_named else R.string.meal_logger_add_favorite_named, product.name)
                ) { onFavoriteClicked(product) }
                itemView.setOnClickListener { onItemClicked(product) }
            }
        }
    }

    inner class FavoriteMealsAdapter(
        private val onMealClicked: (MealEntry) -> Unit,
        private val onEditClicked: (MealEntry) -> Unit,
        private val onRemoveClicked: (MealEntry) -> Unit
    ) : RecyclerView.Adapter<FavoriteMealsAdapter.ViewHolder>() {

        private var items: List<MealEntry> = emptyList()

        fun submitList(list: List<MealEntry>) {
            items = list
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = ViewHolder(inflateRow(parent))
        override fun onBindViewHolder(holder: ViewHolder, position: Int) = holder.bind(items[position])
        override fun getItemCount() = items.size

        inner class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
            private val row = FoodRow(itemView)

            fun bind(meal: MealEntry) {
                row.title.text = meal.name
                row.setText(row.subtitle, meal.components?.takeIf { it.isNotEmpty() }?.joinToString(", ") { it.name })
                row.bindMacros(meal.getAdjustedNutrition())
                row.setText(row.meta, null)
                // Only composed meals can be loaded into the builder for editing.
                if (!meal.components.isNullOrEmpty()) {
                    row.setAction(row.primary, R.drawable.ic_edit, rh.gs(R.string.meal_logger_edit_named, meal.name)) { onEditClicked(meal) }
                } else {
                    row.setAction(row.primary, null)
                }
                row.setAction(row.secondary, R.drawable.ic_favorite_filled, rh.gs(R.string.meal_logger_remove_favorite_named, meal.name)) {
                    onRemoveClicked(meal)
                }
                itemView.setOnClickListener { onMealClicked(meal) }
            }
        }
    }

    inner class FavoriteFoodsAdapter(
        private val onFoodClicked: (FoodProduct) -> Unit,
        private val onRemoveClicked: (FoodProduct) -> Unit
    ) : RecyclerView.Adapter<FavoriteFoodsAdapter.ViewHolder>() {

        private var items: List<FoodProduct> = emptyList()

        fun submitList(list: List<FoodProduct>) {
            items = list
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = ViewHolder(inflateRow(parent))
        override fun onBindViewHolder(holder: ViewHolder, position: Int) = holder.bind(items[position])
        override fun getItemCount() = items.size

        inner class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
            private val row = FoodRow(itemView)

            fun bind(food: FoodProduct) {
                row.title.text = food.name
                row.setText(row.subtitle, listOfNotNull(food.brand, basisLabel(food)).joinToString(" · "))
                row.bindMacros(food.nutrition)
                row.setText(row.meta, null)
                row.setAction(row.primary, null)
                row.setAction(row.secondary, R.drawable.ic_favorite_filled, rh.gs(R.string.meal_logger_remove_favorite_named, food.name)) {
                    onRemoveClicked(food)
                }
                itemView.setOnClickListener { onFoodClicked(food) }
            }
        }
    }

    inner class CustomFoodsAdapter(
        private val onFoodClicked: (FoodProduct) -> Unit,
        private val onEditClicked: (FoodProduct) -> Unit,
        private val onRemoveClicked: (FoodProduct) -> Unit
    ) : RecyclerView.Adapter<CustomFoodsAdapter.ViewHolder>() {

        private var items: List<FoodProduct> = emptyList()

        fun submitList(list: List<FoodProduct>) {
            items = list
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = ViewHolder(inflateRow(parent))
        override fun onBindViewHolder(holder: ViewHolder, position: Int) = holder.bind(items[position])
        override fun getItemCount() = items.size

        inner class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
            private val row = FoodRow(itemView)

            fun bind(food: FoodProduct) {
                row.title.text = food.name
                row.setText(row.subtitle, listOfNotNull(food.brand, basisLabel(food)).joinToString(" · "))
                row.bindMacros(food.nutrition)
                row.setText(row.meta, null)
                row.setAction(row.primary, R.drawable.ic_edit, rh.gs(R.string.meal_logger_edit_named, food.name)) { onEditClicked(food) }
                row.setAction(row.secondary, R.drawable.ic_ml_delete, rh.gs(R.string.meal_logger_delete_custom_named, food.name)) {
                    onRemoveClicked(food)
                }
                itemView.setOnClickListener { onFoodClicked(food) }
            }
        }
    }

    inner class MealComponentsAdapter(
        private val onItemClicked: (Int, MealComponent) -> Unit,
        private val onRemoveClicked: (Int, MealComponent) -> Unit
    ) : RecyclerView.Adapter<MealComponentsAdapter.ViewHolder>() {

        private var items: List<MealComponent> = emptyList()

        fun submitList(list: List<MealComponent>) {
            items = list
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = ViewHolder(inflateRow(parent))
        override fun onBindViewHolder(holder: ViewHolder, position: Int) = holder.bind(items[position], position)
        override fun getItemCount() = items.size

        inner class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
            private val row = FoodRow(itemView)

            fun bind(component: MealComponent, position: Int) {
                row.title.text = component.name
                row.setText(row.subtitle, component.quantityUnit)
                row.bindMacros(component.getTotalNutrition())
                row.setText(row.meta, null)
                row.setAction(row.primary, null)
                row.setAction(row.secondary, R.drawable.ic_ml_close, rh.gs(R.string.meal_logger_remove_component_named, component.name)) {
                    onRemoveClicked(position, component)
                }
                itemView.setOnClickListener { onItemClicked(position, component) }
            }
        }
    }

    inner class RecentMealsAdapter(
        private val onMealClicked: (MealEntry) -> Unit,
        private val onEditClicked: (MealEntry) -> Unit
    ) : RecyclerView.Adapter<RecentMealsAdapter.ViewHolder>() {

        private var items: List<MealEntry> = emptyList()

        fun submitList(list: List<MealEntry>) {
            items = list
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = ViewHolder(inflateRow(parent))
        override fun onBindViewHolder(holder: ViewHolder, position: Int) = holder.bind(items[position])
        override fun getItemCount() = items.size

        inner class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
            private val row = FoodRow(itemView)

            fun bind(meal: MealEntry) {
                row.title.text = meal.name
                row.setText(row.subtitle, SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()).format(Date(meal.timestamp)))
                row.bindMacros(meal.getAdjustedNutrition())
                // Recorded injections are history for this meal, not a suggestion.
                val insulinSummary = meal.insulinEntries?.takeIf { it.isNotEmpty() }?.joinToString(" + ") { entry ->
                    "${String.format(Locale.US, "%.1f", entry.units)} U ${entry.insulinType}"
                }
                row.setText(row.meta, insulinSummary)
                row.setAction(row.primary, null)
                row.setAction(row.secondary, R.drawable.ic_edit, rh.gs(R.string.meal_logger_edit_named, meal.name)) { onEditClicked(meal) }
                itemView.setOnClickListener { onMealClicked(meal) }
            }
        }
    }
}