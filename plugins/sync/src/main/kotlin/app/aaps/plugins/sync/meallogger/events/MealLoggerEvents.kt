package app.aaps.plugins.sync.meallogger.events

import app.aaps.core.interfaces.rx.events.Event
import app.aaps.plugins.sync.meallogger.models.MealEntry
import app.aaps.plugins.sync.meallogger.models.FoodProduct
import app.aaps.plugins.sync.meallogger.models.InsulinDoseResult

/**
 * Event sent when a new meal is logged
 */
class EventMealLogged(
    val mealEntry: MealEntry,
    val insulinDose: InsulinDoseResult?
) : Event()

/**
 * Event for meal logger status updates
 */
class EventMealLoggerStatus(
    val status: String,
    val isSuccess: Boolean = true
) : Event()

/**
 * Event when food product is found from barcode scan
 */
class EventFoodProductFound(
    val product: FoodProduct
) : Event()

/**
 * Event when barcode scan fails
 */
class EventBarcodeScanFailed(
    val error: String
) : Event()

/**
 * Event for logging updates in the meal logger
 */
class EventMealLoggerNewLog(
    val action: String,
    val log: String
) : Event()

/**
 * Event when meal is successfully uploaded to Nightscout
 */
class EventMealUploadedToNightscout(
    val mealId: String,
    val success: Boolean,
    val message: String? = null
) : Event()

/**
 * Event to request insulin dose calculation
 */
class EventCalculateInsulinDose(
    val mealEntry: MealEntry
) : Event()

/**
 * Event with calculated insulin dose result
 */
class EventInsulinDoseCalculated(
    val result: InsulinDoseResult
) : Event()

/**
 * Event for food search results
 */
class EventFoodSearchResults(
    val query: String,
    val results: List<FoodProduct>,
    val totalCount: Int,
    val page: Int = 1,
    val pageSize: Int = 20
) : Event()

/**
 * Event with Diabetes Copilot meal dose suggestion
 */
class EventDiabetesCopilotMealDose(
    val mealId: String,
    val suggestion: String,
    val success: Boolean,
    val error: String? = null
) : Event()

/**
 * Event when favorites list changes
 */
class EventFavoritesChanged : Event()

/**
 * Event when recent meals list is updated
 */
class EventRecentMealsUpdated(
    val recentMeals: List<MealEntry>
) : Event()

/**
 * Event to request editing an existing meal
 */
class EventEditMeal(
    val mealEntry: MealEntry
) : Event()

/**
 * Event when a meal has been updated (edited)
 */
class EventMealUpdated(
    val mealEntry: MealEntry,
    val success: Boolean,
    val error: String? = null
) : Event()
