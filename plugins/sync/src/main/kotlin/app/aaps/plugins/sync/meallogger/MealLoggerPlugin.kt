package app.aaps.plugins.sync.meallogger

import android.content.Context
import android.content.ContentResolver
import android.net.Uri
import androidx.preference.PreferenceManager
import app.aaps.core.data.model.BS
import app.aaps.core.data.model.data.Block
import app.aaps.core.data.model.DS
import app.aaps.core.data.model.ICfg
import app.aaps.core.data.model.TE
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.data.ue.Action
import app.aaps.core.data.ue.Sources
import app.aaps.core.data.ue.ValueWithUnit
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.iob.GlucoseStatusProvider
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.overview.LastBgData
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.profile.ProfileUtil
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.AapsSchedulers
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.sharedPreferences.SP
import app.aaps.core.interfaces.sync.DataSyncSelector
import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.IntKey
import app.aaps.core.keys.Preferences
import app.aaps.plugins.sync.R
import app.aaps.plugins.sync.meallogger.api.FoodDatabaseProvider
import app.aaps.plugins.sync.meallogger.api.FoodSearchMerger
import app.aaps.plugins.sync.meallogger.api.MealLoggerBackendApi
import app.aaps.plugins.sync.meallogger.api.MealDoseResponse
import app.aaps.plugins.sync.meallogger.events.*
import app.aaps.plugins.sync.meallogger.models.*
import io.reactivex.rxjava3.disposables.CompositeDisposable
import io.reactivex.rxjava3.kotlin.plusAssign
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

/**
 * MealLogger Plugin - Log meals directly from AndroidAPS with barcode scanning
 * and food database integration. Uploads nutrition data via Nightscout V3.
 */
@Singleton
class MealLoggerPlugin @Inject constructor(
    aapsLogger: AAPSLogger,
    rh: ResourceHelper,
    private val sp: SP,
    private val rxBus: RxBus,
    private val aapsSchedulers: AapsSchedulers,
    private val context: Context,
    private val foodDatabaseProvider: FoodDatabaseProvider,
    private val localJournal: LocalJournal,
    private val activePlugin: ActivePlugin,
    private val mealLoggerBackendApi: MealLoggerBackendApi,
    private val persistenceLayer: PersistenceLayer,
    private val profileFunction: ProfileFunction,
    private val profileUtil: ProfileUtil,
    private val glucoseStatusProvider: GlucoseStatusProvider,
    private val lastBgData: LastBgData,
    private val preferences: Preferences
) : PluginBase(
    PluginDescription()
        .mainType(PluginType.SYNC)
        .fragmentClass(MealLoggerFragment::class.java.name)
        .pluginIcon(R.drawable.ic_meal_logger)
        .pluginName(R.string.meal_logger_title)
        .shortName(R.string.meal_logger_short_name)
        .preferencesId(R.xml.pref_meal_logger)
        .description(R.string.description_meal_logger),
    aapsLogger, rh
) {
    private val disposable = CompositeDisposable()
    private var scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    // Serializes journal writes so a delete cannot interleave with an in-flight save of the same entry.
    private val journalMutex = Mutex()
    
    // Favorites storage keys
    private val FAVORITE_MEALS_KEY = "meal_logger_favorite_meals"
    private val FAVORITE_FOODS_KEY = "meal_logger_favorite_foods"
    private val CUSTOM_FOODS_KEY = "meal_logger_custom_foods"
    private val RECENT_MEALS_KEY = "meal_logger_recent_meals"
    private val MAX_RECENT_MEALS = 5

    private companion object {
        const val INJECTION_MARKER = "MealLogger injection:"
        val EXPORTED_THERAPY_TYPES = setOf(
            TE.Type.CANNULA_CHANGE, TE.Type.INSULIN_CHANGE, TE.Type.PUMP_BATTERY_CHANGE,
            TE.Type.SENSOR_CHANGE, TE.Type.SENSOR_STARTED, TE.Type.SENSOR_STOPPED,
            TE.Type.FINGER_STICK_BG_VALUE, TE.Type.EXERCISE, TE.Type.APS_OFFLINE
        )
        const val EXPORT_LIMITATIONS =
            "Times are epoch milliseconds; ranges are [from, until). " +
                "profileSwitches schedules already include the profile percentage and timeshift; do not apply them again. " +
                "scheduledBasalSegments is the AAPS effective scheduled basal in deviceTimeZone (null = unknown, before the first profile switch), " +
                "not verified pump delivery: the pump rounds rates and may apply a daylight-saving change late. " +
                "Delivered basal is the scheduled basal unless a temporary basal is active; percent temporary basals are relative to the scheduled rate at each moment. " +
                "offlineEvents are context: a suspended loop can still deliver scheduled basal; pump suspensions also appear as temporary basals. " +
                "Do not add an extended bolus and its emulating temporary basal together. " +
                "New journal injections also create AAPS boluses; an aapsBolus with journalEventId is the same dose as that journal injection, not a second dose. " +
                "Legacy journal-only injections may have no matching AAPS bolus. Entries with accountInLoop=false are excluded from loop IOB but can affect autosens. " +
                "lowTreatment events are journal-only (not AAPS carbs) and record what was taken, not that a low occurred. " +
                "Check-in hunger and energy use 1-5 scales (1 = not hungry / very low energy, 5 = very hungry / very high energy). " +
                "Meals near the end of the range may lack a full 6-hour glucose window."
    }
    
    override fun onStart() {
        super.onStart()
        if (!scope.isActive) scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        
        // Subscribe to meal logging events
        disposable += rxBus
            .toObservable(EventCalculateInsulinDose::class.java)
            .observeOn(aapsSchedulers.io)
            .subscribe({ event ->
                calculateInsulinDose(event.mealEntry)
            }, { aapsLogger.error(LTag.MEALLOGGER, "Error calculating insulin dose", it) })
        
        aapsLogger.debug(LTag.MEALLOGGER, "MealLogger plugin started")
    }
    
    override fun onStop() {
        disposable.clear()
        scope.cancel()
        super.onStop()
    }
    
    // ================== Food Search ==================
    
    /**
     * Search every food database at once, ranking your saved foods with the online results.
     */
    fun searchFood(query: String, page: Int = 1, callback: (Result<FoodSearchResult>) -> Unit) {
        scope.launch {
            val localMatches = if (page == 1) localFoodMatches(query) else emptyList()
            val result = foodDatabaseProvider.searchProducts(query, page, localProducts = localMatches)
            withContext(Dispatchers.Main) {
                callback(result)
                result.onSuccess { searchResult ->
                    rxBus.send(EventFoodSearchResults(query, searchResult.products, searchResult.totalCount, page, searchResult.pageSize, searchResult.warnings))
                }
            }
        }
    }
    
    /** Saved custom and favorite foods containing every query word, in any order. */
    private fun localFoodMatches(query: String): List<FoodProduct> {
        val queryTokens = FoodSearchMerger.tokens(query)
        if (queryTokens.isEmpty()) return emptyList()
        return (getCustomFoods() + getFavoriteFoods()).distinctBy { it.barcode }.filter { food ->
            val foodTokens = FoodSearchMerger.tokens("${food.name} ${food.brand.orEmpty()}")
            queryTokens.all { q -> foodTokens.any { it == q || (q.length >= 3 && it.startsWith(q)) } }
        }
    }
    
    /**
     * Look up food by barcode
     */
    fun lookupBarcode(barcode: String, callback: (Result<FoodProduct>) -> Unit) {
        scope.launch {
            val result = foodDatabaseProvider.getProductByBarcode(barcode)
            withContext(Dispatchers.Main) {
                callback(result)
                result.onSuccess { product ->
                    rxBus.send(EventFoodProductFound(product))
                }.onFailure { error ->
                    rxBus.send(EventBarcodeScanFailed(error.message ?: "Unknown error"))
                }
            }
        }
    }
    
    /** Save a meal locally; this operation does not modify pump or loop treatments. */
    fun logMeal(mealEntry: MealEntry, callback: ((Boolean, String?) -> Unit)? = null) {
        scope.launch {
            try {
                importRecentMeals()
                localJournal.save(JournalEvent(mealEntry.id, "meal", mealEntry.timestamp, serializeMealEntry(mealEntry, true)))
                try {
                    addToRecentMeals(mealEntry)
                } catch (e: Exception) {
                    aapsLogger.error(LTag.MEALLOGGER, "Meal saved, but recent-meal shortcut could not be updated", e)
                }
                
                withContext(Dispatchers.Main) {
                    rxBus.send(EventMealLogged(mealEntry, null))
                    rxBus.send(EventMealLoggerStatus("Meal saved on this phone", true))
                    callback?.invoke(true, null)
                }
            } catch (e: Exception) {
                aapsLogger.error(LTag.MEALLOGGER, "Error logging meal", e)
                withContext(Dispatchers.Main) {
                    rxBus.send(EventMealLoggerStatus("Error: ${e.message}", false))
                    callback?.invoke(false, e.message)
                }
            }
        }
    }

    private fun importRecentMeals() {
        if (sp.getBoolean("meal_logger_journal_migrated", false)) return
        getRecentMeals().forEach { meal ->
            if (localJournal.find(meal.id) == null) {
                localJournal.save(JournalEvent(meal.id, "meal", meal.timestamp, serializeMealEntry(meal, true)))
            }
        }
        sp.putBoolean("meal_logger_journal_migrated", true)
    }

    /** [isEdit] marks a change to an existing entry; it fails instead of recreating an entry deleted meanwhile. */
    fun saveJournalEvent(
        type: String, timestamp: Long, data: JSONObject, id: String = UUID.randomUUID().toString(), isEdit: Boolean = false,
        callback: (Result<JournalEvent>) -> Unit
    ) {
        scope.launch {
            val result = runCatching {
                journalMutex.withLock {
                    require(timestamp > 0 && timestamp <= System.currentTimeMillis() + 60000L)
                    importRecentMeals()
                    if (isEdit) checkNotNull(localJournal.find(id)) { "This entry was deleted" }
                    when (type) {
                        "injection" -> {
                            require(data.getString("insulinType") in listOf("Lyumjev", "Regular Insulin"))
                            require(data.getDouble("units").let { it.isFinite() && it > 0 })
                            val prior = localJournal.find(id)
                            require(prior == null || prior.type == "injection") { "Journal ID belongs to a different entry" }
                            if (prior != null && !prior.data.has("aapsLinkState")) {
                                require(!data.optBoolean("accountInLoop", false)) { "Legacy journal-only injections cannot be included in loop IOB" }
                                localJournal.save(JournalEvent(id, type, timestamp, data))
                                return@runCatching JournalEvent(id, type, timestamp, data)
                            }
                            val accountInLoop = data.optBoolean("accountInLoop", false)
                            val marker = injectionMarker(id)
                            val originalTimestamp = prior?.data?.optLong("aapsOriginalTimestamp", prior.timestamp) ?: timestamp
                            val matches = injectionBoluses(id, prior?.let(::injectionSearchFrom) ?: timestamp)
                            check(matches.size <= 1) { "Multiple AAPS treatments match this injection; delete it from History to remove them all" }
                            val existing = matches.singleOrNull()
                            check(existing == null || existing.isValid) { "This AAPS treatment was removed; it cannot be recreated by editing the journal" }
                            // Earliest time any linked bolus can have, so later edits and deletion find it after time changes.
                            val searchFrom = (matches.map { it.timestamp } + timestamp).min()
                            val pending = JSONObject(data.toString()).put("aapsLinkState", "pending")
                                .put("aapsOriginalTimestamp", originalTimestamp).put("aapsSearchFrom", searchFrom)
                            localJournal.save(JournalEvent(id, type, timestamp, pending))
                            val insulinType = data.getString("insulinType")
                            val (label, dia, peak) = getInsulinConfig(insulinType, profileFunction.getProfile()?.dia ?: 5.0)
                            val bolus = (existing ?: BS(
                                timestamp = timestamp, amount = data.getDouble("units"), type = BS.Type.NORMAL
                            )).copy(
                                timestamp = timestamp,
                                amount = data.getDouble("units"),
                                notes = marker,
                                icfg = ICfg(label, (dia * 3600000.0).toLong(), (peak * 60000.0).toLong()),
                                accountInLoop = accountInLoop
                            )
                            if (existing == null || !bolus.contentEqualsTo(existing)) {
                                val saved = persistenceLayer.insertOrUpdateBolus(
                                    bolus, Action.BOLUS, Sources.MealLogger, marker
                                ).blockingGet()
                                check(saved.inserted.isNotEmpty() || saved.updated.isNotEmpty()) { "AAPS did not confirm saving the injection" }
                            }
                            data.put("accountInLoop", accountInLoop).put("aapsLinkState", "linked")
                                .put("aapsOriginalTimestamp", originalTimestamp).put("aapsSearchFrom", searchFrom)
                        }
                        "workout" -> {
                            require(data.getString("name").isNotBlank())
                            if (data.has("endTimestamp")) require(data.getLong("endTimestamp") >= timestamp)
                        }
                        JournalValidation.TYPE_CHECKIN -> JournalValidation.validateCheckin(data)
                        JournalValidation.TYPE_LOW_TREATMENT -> JournalValidation.validateLowTreatment(data)
                        else -> throw IllegalArgumentException("Unknown journal event type: $type")
                    }
                    JournalEvent(id, type, timestamp, data).also(localJournal::save)
                }
            }
            result.onFailure { aapsLogger.error(LTag.MEALLOGGER, "Could not save journal event", it) }
            withContext(Dispatchers.Main) { callback(result) }
        }
    }

    fun listJournalEvents(callback: (Result<List<JournalEvent>>) -> Unit) {
        scope.launch {
            val result = runCatching {
                importRecentMeals()
                localJournal.list()
            }
            result.onFailure { aapsLogger.error(LTag.MEALLOGGER, "Could not read journal", it) }

            withContext(Dispatchers.Main) { callback(result) }
        }
    }

    /**
     * Delete a journal entry. For an injection linked to AAPS, the matching AAPS bolus is invalidated
     * first (as deleting it from Treatments would), so IOB no longer counts a dose removed from the journal.
     * Legacy journal-only injections are removed from the journal only.
     */
    fun deleteJournalEvent(id: String, callback: (Result<Unit>) -> Unit) {
        scope.launch {
            val result = runCatching {
                journalMutex.withLock {
                    importRecentMeals()
                    val event = checkNotNull(localJournal.find(id)) { "Entry no longer exists" }
                    if (event.type == "injection" && event.data.has("aapsLinkState")) {
                        val marker = injectionMarker(id)
                        injectionBoluses(id, injectionSearchFrom(event))
                            .filter { it.isValid }
                            .forEach { bolus ->
                                val removed = persistenceLayer.invalidateBolus(
                                    bolus.id, Action.BOLUS_REMOVED, Sources.MealLogger, marker,
                                    listOf(ValueWithUnit.Timestamp(bolus.timestamp), ValueWithUnit.Insulin(bolus.amount))
                                ).blockingGet()
                                check(removed.invalidated.isNotEmpty()) { "AAPS did not confirm removing the injection" }
                            }
                    }
                    check(localJournal.delete(id)) { "Entry no longer exists" }
                    if (event.type == "meal") removeFromRecentMeals(id)
                }
            }
            result.onFailure { aapsLogger.error(LTag.MEALLOGGER, "Could not delete journal event", it) }
            withContext(Dispatchers.Main) { callback(result) }
        }
    }

    private fun injectionMarker(id: String) = "$INJECTION_MARKER$id"

    /** Entries saved before aapsSearchFrom was recorded may have boluses at any earlier time, so scan everything. */
    private fun injectionSearchFrom(event: JournalEvent): Long =
        if (event.data.has("aapsSearchFrom")) event.data.getLong("aapsSearchFrom") else 0L

    /** All AAPS boluses (valid or not) linked to this journal injection at or after [from]. */
    private fun injectionBoluses(id: String, from: Long): List<BS> {
        val marker = injectionMarker(id)
        return persistenceLayer.getBolusesFromTimeIncludingInvalid((from - 1L).coerceAtLeast(0L), true).blockingGet()
            .filter { it.notes == marker }
    }

    private fun removeFromRecentMeals(id: String) {
        try {
            val recentMeals = getRecentMeals()
            val remaining = recentMeals.filterNot { it.id == id }
            if (remaining.size != recentMeals.size) {
                saveRecentMeals(remaining)
                rxBus.send(EventRecentMealsUpdated(remaining))
            }
        } catch (e: Exception) {
            aapsLogger.error(LTag.MEALLOGGER, "Meal deleted, but recent-meal shortcut could not be updated", e)
        }
    }

    fun mealFromJournal(event: JournalEvent): MealEntry? =
        if (event.type == "meal") deserializeMealEntry(event.data) else null

    private fun blockSchedule(blocks: List<Block>, valueName: String): JSONArray = JSONArray().apply {
        var start = 0L
        blocks.forEach {
            put(JSONObject().put("startMinute", start / 60_000L).put(valueName, it.amount))
            start += it.duration
        }
    }

    fun exportJournal(from: Long, until: Long, callback: (Result<String>) -> Unit) {
        scope.launch {
            val result = runCatching {
                require(from < until && until <= System.currentTimeMillis() + 86400000L)
                importRecentMeals()
                val events = JSONArray()
                localJournal.list(from, until).asReversed().forEach { event ->
                    events.put(JSONObject(event.data.toString()).apply {
                        put("id", event.id)
                        put("type", event.type)
                        put("timestamp", event.timestamp)
                    })
                }

                val glucose = JSONArray()
                persistenceLayer.getBgReadingsDataFromTimeToTime(from, until, true).filter { it.isValid && it.timestamp < until }.forEach {
                    glucose.put(JSONObject().put("timestamp", it.timestamp).put("mgdl", it.value))
                }
                val boluses = JSONArray()
                persistenceLayer.getBolusesFromTimeToTime(from, until, true).filter { it.isValid && it.timestamp < until }.forEach {
                    boluses.put(JSONObject().put("timestamp", it.timestamp).put("units", it.amount)
                        .put("type", it.type.name).put("accountInLoop", it.accountInLoop)
                        .put("insulinLabel", it.icfg?.insulinLabel)
                        .put("journalEventId", it.notes?.takeIf { n -> n.startsWith(INJECTION_MARKER) }?.removePrefix(INJECTION_MARKER)))
                }
                val basals = JSONArray()
                persistenceLayer.getTemporaryBasalsActiveBetweenTimeAndTime(from, until).filter { it.isValid }.forEach {
                    basals.put(JSONObject().put("timestamp", it.timestamp).put("durationMs", it.duration)
                        .put("rate", it.rate).put("isAbsolute", it.isAbsolute).put("type", it.type.name))
                }
                val extended = JSONArray()
                persistenceLayer.getExtendedBolusesStartingFromTimeToTime(0L, until, true)
                    .filter { it.isValid && it.end > from }.forEach {
                        extended.put(JSONObject().put("timestamp", it.timestamp).put("durationMs", it.duration)
                            .put("units", it.amount).put("emulatingTempBasal", it.isEmulatingTempBasal))
                    }
                val zone = ZoneId.systemDefault()
                val profileSwitches = (listOfNotNull(persistenceLayer.getEffectiveProfileSwitchActiveAt(from)) +
                    persistenceLayer.getEffectiveProfileSwitchesFromTimeToTime(from, until, true))
                    .filter { it.isValid && it.timestamp < until }.distinctBy { it.id }.sortedBy { it.timestamp }
                val profiles = JSONArray()
                profileSwitches.forEach { eps ->
                    profiles.put(JSONObject().put("timestamp", eps.timestamp).put("utcOffsetMs", eps.utcOffset)
                        .put("profileName", eps.originalCustomizedName)
                        .put("originalPercentage", eps.originalPercentage).put("originalTimeshiftMs", eps.originalTimeshift)
                        .put("originalDurationMs", eps.originalDuration).put("originalEnd", eps.originalEnd)
                        .put("glucoseUnit", eps.glucoseUnit.name)
                        .put("insulin", JSONObject().put("label", eps.iCfg.insulinLabel)
                            .put("diaHours", eps.iCfg.insulinEndTime / 3_600_000.0).put("peakMinutes", eps.iCfg.peak / 60_000.0))
                        .put("basalSchedule", blockSchedule(eps.basalBlocks, "unitsPerHour"))
                        .put("isfSchedule", blockSchedule(eps.isfBlocks, "value"))
                        .put("icSchedule", blockSchedule(eps.icBlocks, "gramsPerUnit"))
                        .put("targetSchedule", JSONArray().apply {
                            var start = 0L
                            eps.targetBlocks.forEach {
                                put(JSONObject().put("startMinute", start / 60_000L).put("low", it.lowTarget).put("high", it.highTarget))
                                start += it.duration
                            }
                        }))
                }
                val scheduled = JSONArray()
                ScheduledBasal.segments(
                    profileSwitches.map { ScheduledBasal.EffectiveSchedule(it.timestamp, it.basalBlocks) }, from, until, zone
                ).forEach { scheduled.put(JSONObject().put("start", it.start).put("end", it.end).put("unitsPerHour", it.unitsPerHour ?: JSONObject.NULL)) }

                val targets = JSONArray()
                (listOfNotNull(persistenceLayer.getTemporaryTargetActiveAt(from)) +
                    persistenceLayer.getTemporaryTargetDataFromTime(from, true).blockingGet())
                    .filter { it.isValid && it.timestamp < until }.distinctBy { it.id }.forEach {
                        targets.put(JSONObject().put("timestamp", it.timestamp).put("durationMs", it.duration)
                            .put("lowMgdl", it.lowTarget).put("highMgdl", it.highTarget).put("reason", it.reason.name))
                    }
                val therapy = JSONArray()
                persistenceLayer.getTherapyEventDataFromToTime(from, until).blockingGet()
                    .filter { it.isValid && it.timestamp < until && it.type in EXPORTED_THERAPY_TYPES }.forEach {
                        therapy.put(JSONObject().put("timestamp", it.timestamp).put("type", it.type.name).put("durationMs", it.duration)
                            .put("glucose", it.glucose).put("glucoseUnit", it.glucose?.let { _ -> it.glucoseUnit.name })
                            .put("glucoseType", it.glucoseType?.name))
                    }
                val offline = JSONArray()
                (listOfNotNull(persistenceLayer.getOfflineEventActiveAt(from)) +
                    persistenceLayer.getOfflineEventsFromTimeToTime(from, until, true))
                    .filter { it.isValid && it.timestamp < until }.distinctBy { it.id }.forEach {
                        offline.put(JSONObject().put("timestamp", it.timestamp).put("durationMs", it.duration).put("reason", it.reason.name))
                    }
                val carbs = JSONArray()
                persistenceLayer.getCarbsFromTimeNotExpanded(from, true).blockingGet()
                    .filter { it.isValid && it.timestamp < until && (if (it.duration > 0) it.timestamp + it.duration > from else it.timestamp >= from) }.forEach {
                        carbs.put(JSONObject().put("timestamp", it.timestamp).put("grams", it.amount).put("durationMs", it.duration))
                    }

                JSONObject().put("schemaVersion", 2).put("from", from).put("until", until)
                    .put("generatedAt", System.currentTimeMillis()).put("deviceTimeZone", zone.id)
                    .put("journalEvents", events)
                    .put("glucose", glucose).put("aapsBoluses", boluses).put("temporaryBasals", basals)
                    .put("extendedBoluses", extended)
                    .put("profileSwitches", profiles).put("scheduledBasalSegments", scheduled)
                    .put("temporaryTargets", targets).put("therapyEvents", therapy).put("offlineEvents", offline)
                    .put("aapsCarbs", carbs)
                    .put("limitations", EXPORT_LIMITATIONS)
                    .toString(2)
            }
            result.onFailure { aapsLogger.error(LTag.MEALLOGGER, "Could not prepare journal export", it) }
            withContext(Dispatchers.Main) { callback(result) }
        }
    }

    fun exportJournalTo(resolver: ContentResolver, uri: Uri, from: Long, until: Long, callback: (Result<Unit>) -> Unit) {
        exportJournal(from, until) { exportResult ->
            exportResult.onSuccess { json ->
                scope.launch {
                    val written = runCatching {
                        resolver.openOutputStream(uri, "wt")?.bufferedWriter()?.use { it.write(json) }
                            ?: error("Could not open the selected file")
                        sp.putLong("meal_logger_last_export", System.currentTimeMillis())
                    }
                    written.onFailure { aapsLogger.error(LTag.MEALLOGGER, "Could not export local journal", it) }
                    withContext(Dispatchers.Main) { callback(written) }
                }
            }.onFailure { callback(Result.failure(it)) }
        }
    }
    
    /**
     * Insert insulin boluses into the AAPS database for IOB tracking.
     * These are marked as manual records with accountInLoop=false so they:
     * - Show up in IOB on overview
     * - Show up in Treatments > Bolus
     * - Sync to Nightscout
     * - Do NOT affect closed loop decisions
     */
    private suspend fun insertInsulinBoluses(mealEntry: MealEntry) {
        val insulinEntries = mealEntry.insulinEntries
        if (insulinEntries.isNullOrEmpty()) {
            aapsLogger.debug(LTag.MEALLOGGER, "No insulin entries to insert for meal: ${mealEntry.name}")
            return
        }
        
        val profile = profileFunction.getProfile()
        val defaultDia = profile?.dia ?: 5.0
        
        for (entry in insulinEntries) {
            try {
                // Determine insulin configuration based on type
                val (insulinLabel, diaHours, peakMinutes) = getInsulinConfig(entry.insulinType, defaultDia)
                
                // Create bolus object
                val bolus = BS(
                    timestamp = entry.timestamp,
                    amount = entry.units,
                    type = BS.Type.NORMAL,
                    notes = "MealLogger meal:${mealEntry.id} - ${mealEntry.name}",
                    isValid = true,
                    icfg = ICfg(
                        insulinLabel = insulinLabel,
                        insulinEndTime = (diaHours * 3600000.0).toLong(),
                        peak = (peakMinutes * 60000.0).toLong()
                    ),
                    accountInLoop = false  // Manual record - don't affect loop decisions
                )
                
                // Insert into database
                disposable += persistenceLayer.insertOrUpdateBolus(
                    bolus = bolus,
                    action = Action.BOLUS,
                    source = Sources.MealLogger,
                    note = "MealLogger meal:${mealEntry.id} - ${mealEntry.name}"
                ).subscribe(
                    { _ ->
                        aapsLogger.info(LTag.MEALLOGGER, "Inserted bolus for meal ${mealEntry.name}: ${entry.units}U ${entry.insulinType}")
                    },
                    { error ->
                        aapsLogger.error(LTag.MEALLOGGER, "Failed to insert bolus: ${error.message}", error)
                    }
                )
            } catch (e: Exception) {
                aapsLogger.error(LTag.MEALLOGGER, "Error inserting bolus for ${entry.insulinType}: ${e.message}", e)
            }
        }
    }
    
    /**
     * Get insulin configuration (label, DIA hours, peak minutes) for a given insulin type
     */
    private fun getInsulinConfig(insulinType: String, defaultDia: Double): Triple<String, Double, Double> {
        return when (insulinType.lowercase()) {
            "lyumjev" -> Triple("Lyumjev", defaultDia, 45.0)
            "fiasp" -> Triple("Fiasp", defaultDia, 55.0)
            "novolog", "novorapid", "aspart" -> Triple("NovoRapid", defaultDia, 75.0)
            "humalog", "lispro" -> Triple("Humalog", defaultDia, 75.0)
            "apidra" -> Triple("Apidra", defaultDia, 75.0)
            "regular insulin", "humulin r", "regular", "humulin" -> Triple("Regular Insulin", preferences.get(DoubleKey.RegularInsulinDia), 0.0)
            else -> Triple(insulinType, defaultDia, 75.0) // Default to rapid-acting profile
        }
    }
    
    /**
     * Update insulin boluses when a meal is edited.
     * This invalidates old boluses for the meal and inserts new ones.
     */
    private suspend fun updateInsulinBoluses(mealEntry: MealEntry) {
        
        // First, find and invalidate any existing boluses for this meal
        // We identify them by the notes field containing the meal identifier
        try {
            val now = System.currentTimeMillis()
            val lookbackMs = 24 * 60 * 60 * 1000L // 24 hours
            val existingBoluses = persistenceLayer.getBolusesFromTime(now - lookbackMs, true).blockingGet()
            
            for (bolus in existingBoluses) {
                // Check if this bolus belongs to this meal (by meal ID in notes or by meal name)
                val bolusNotes = bolus.notes ?: ""
                if (bolusNotes.contains("MealLogger: ${mealEntry.name}") || 
                    bolusNotes.contains("MealLogger meal:${mealEntry.id}")) {
                    // Invalidate this bolus
                    val invalidatedBolus = bolus.copy(isValid = false)
                    disposable += persistenceLayer.insertOrUpdateBolus(
                        bolus = invalidatedBolus,
                        action = Action.BOLUS_REMOVED,
                        source = Sources.MealLogger,
                        note = "Updated meal: ${mealEntry.name}"
                    ).subscribe(
                        { aapsLogger.info(LTag.MEALLOGGER, "Invalidated old bolus for meal update: ${bolus.amount}U") },
                        { error -> aapsLogger.error(LTag.MEALLOGGER, "Failed to invalidate bolus: ${error.message}", error) }
                    )
                }
            }
        } catch (e: Exception) {
            aapsLogger.error(LTag.MEALLOGGER, "Error invalidating old boluses: ${e.message}", e)
        }
        
        // Now insert new boluses for the updated insulin entries
        val insulinEntries = mealEntry.insulinEntries
        if (insulinEntries.isNullOrEmpty()) {
            aapsLogger.debug(LTag.MEALLOGGER, "No insulin entries to insert for updated meal: ${mealEntry.name}")
            return
        }
        
        val profile = profileFunction.getProfile()
        val defaultDia = profile?.dia ?: 5.0
        
        for (entry in insulinEntries) {
            try {
                val (insulinLabel, diaHours, peakMinutes) = getInsulinConfig(entry.insulinType, defaultDia)
                
                val bolus = BS(
                    timestamp = entry.timestamp,
                    amount = entry.units,
                    type = BS.Type.NORMAL,
                    notes = "MealLogger meal:${mealEntry.id} - ${mealEntry.name}",
                    isValid = true,
                    icfg = ICfg(
                        insulinLabel = insulinLabel,
                        insulinEndTime = (diaHours * 3600000.0).toLong(),
                        peak = (peakMinutes * 60000.0).toLong()
                    ),
                    accountInLoop = false
                )
                
                disposable += persistenceLayer.insertOrUpdateBolus(
                    bolus = bolus,
                    action = Action.BOLUS,
                    source = Sources.MealLogger,
                    note = "MealLogger meal:${mealEntry.id} - ${mealEntry.name}"
                ).subscribe(
                    { aapsLogger.info(LTag.MEALLOGGER, "Inserted updated bolus for meal ${mealEntry.name}: ${entry.units}U ${entry.insulinType}") },
                    { error -> aapsLogger.error(LTag.MEALLOGGER, "Failed to insert updated bolus: ${error.message}", error) }
                )
            } catch (e: Exception) {
                aapsLogger.error(LTag.MEALLOGGER, "Error inserting updated bolus for ${entry.insulinType}: ${e.message}", e)
            }
        }
    }
    
    /**
     * Request AI-suggested dose preview for currently selected food/meal WITHOUT logging.
     * This allows users to see what dose the AI would suggest before committing to log the meal.
     */
    fun requestAIDoseSuggestionPreview(mealEntry: MealEntry, additionalContext: String? = null) {
        val aiEnabled = sp.getBoolean("meal_logger_ai_suggestion_enabled", false)
        if (!aiEnabled) {
            rxBus.send(EventMealLoggerStatus("AI suggestions are disabled", false))
            return
        }
        
        aapsLogger.info(LTag.MEALLOGGER, "Requesting AI dose preview (no logging) for: ${mealEntry.name}")
        rxBus.send(EventMealLoggerStatus("Getting AI dose suggestion...", true))
        
        // Use the same backend API as logged meals
        requestAIMealDose(mealEntry, additionalContext)
    }
    
    /**
     * Request AI-suggested meal dose from the backend
     */
    private fun requestAIMealDose(mealEntry: MealEntry, additionalContext: String? = null) {
        val mealId = mealEntry.id
        // Get the configured LLM model from preferences
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val backendUrl = prefs.getString("diabetes_copilot_backend_url", "") ?: ""
        val llmModel = prefs.getString("diabetes_copilot_llm_model", null)
        
        // Set the backend URL if configured
        if (backendUrl.isNotEmpty()) {
            mealLoggerBackendApi.setBaseUrl(backendUrl)
        }
        
        aapsLogger.info(LTag.MEALLOGGER, "Requesting AI meal dose suggestion for meal: $mealId")
        rxBus.send(EventMealLoggerStatus("Getting AI dose suggestion...", true))
        
        val mealJson = serializeMealEntry(mealEntry, includeComponents = false)

        mealLoggerBackendApi.sendMealDoseRequest(
            mealData = mealJson,
            lookbackMinutes = 60,
            llmModel = llmModel,
            additionalContext = additionalContext,
            callback = object : MealLoggerBackendApi.MealDoseCallback {
                override fun onMealDoseReceived(response: MealDoseResponse) {
                    aapsLogger.info(LTag.MEALLOGGER, "Received AI meal dose suggestion: ${response.success}")
                    
                    if (response.success && response.response.isNotEmpty()) {
                        rxBus.send(EventDiabetesCopilotMealDose(
                            mealId = mealId,
                            suggestion = response.response,
                            success = true,
                            error = null
                        ))
                        rxBus.send(EventMealLoggerStatus("AI dose suggestion received", true))
                    } else {
                        val errorMsg = response.error ?: "No suggestion available"
                        rxBus.send(EventDiabetesCopilotMealDose(
                            mealId = mealId,
                            suggestion = "",
                            success = false,
                            error = errorMsg
                        ))
                        rxBus.send(EventMealLoggerStatus("AI suggestion: $errorMsg", false))
                    }
                }
                
                override fun onMealDoseError(error: String) {
                    aapsLogger.error(LTag.MEALLOGGER, "Error getting AI meal dose: $error")
                    rxBus.send(EventDiabetesCopilotMealDose(
                        mealId = mealId,
                        suggestion = "",
                        success = false,
                        error = error
                    ))
                    rxBus.send(EventMealLoggerStatus("AI suggestion error: $error", false))
                }
            }
        )
    }
    
    /**
     * Upload meal to Nightscout as devicestatus entry using the same pattern as Samsung Health sync
     */
    private suspend fun uploadMealToNightscout(mealEntry: MealEntry): Boolean {
        val nsClient = activePlugin.activeNsClient
        if (nsClient == null) {
            aapsLogger.warn(LTag.MEALLOGGER, "NSClient is not available for upload")
            return false
        }

        return try {
            val adjustedNutrition = mealEntry.getAdjustedNutrition()
            val netCarbs = adjustedNutrition.getNetCarbs()
            
            // Create a device status entry with MealLogger nutrition data
            val deviceStatus = DS(
                timestamp = mealEntry.timestamp,
                uploaderBattery = 100,
                isCharging = null
            ).apply {
                device = "MealLogger"
                
                // Create samsungHealth JSON matching the MealLoggerNutrition schema
                // We reuse the samsungHealth field for compatibility with existing backend
                val nutritionJson = JSONObject().apply {
                    put("id", mealEntry.id)
                    put("dataType", "NUTRITION")
                    put("displayName", "Meal: ${mealEntry.name}")
                    put("value", adjustedNutrition.calories)
                    
                    // Meal identification
                    put("title", mealEntry.name)
                    mealEntry.barcode?.let { put("barcode", it) }
                    put("source", mealEntry.source.name)
                    
                    // Core nutrition
                    put("calories", adjustedNutrition.calories)
                    put("carbohydrate", adjustedNutrition.carbohydrate)
                    put("protein", adjustedNutrition.protein)
                    put("totalFat", adjustedNutrition.totalFat)
                    put("netCarbs", netCarbs)
                    
                    // Detailed nutrition
                    adjustedNutrition.fiber?.let { put("dietaryFiber", it) }
                    adjustedNutrition.sugar?.let { put("sugar", it) }
                    adjustedNutrition.sugarAlcohols?.let { put("sugarAlcohols", it) }
                    adjustedNutrition.sodium?.let { put("sodium", it) }
                    adjustedNutrition.saturatedFat?.let { put("saturatedFat", it) }
                    adjustedNutrition.transFat?.let { put("transFat", it) }
                    adjustedNutrition.cholesterol?.let { put("cholesterol", it) }
                    adjustedNutrition.potassium?.let { put("potassium", it) }
                    adjustedNutrition.vitaminA?.let { put("vitaminA", it) }
                    adjustedNutrition.vitaminC?.let { put("vitaminC", it) }
                    adjustedNutrition.calcium?.let { put("calcium", it) }
                    adjustedNutrition.iron?.let { put("iron", it) }
                    
                    // Serving info
                    put("servingSize", mealEntry.servingSize)
                    put("servingUnit", mealEntry.servingUnit)
                    
                    mealEntry.notes?.let { put("notes", it) }
                    
                    // Include insulin entries if present
                    val insulinEntries = mealEntry.insulinEntries
                    if (!insulinEntries.isNullOrEmpty()) {
                        val insulinArray = org.json.JSONArray()
                        insulinEntries.forEach { entry ->
                            insulinArray.put(JSONObject().apply {
                                put("id", entry.id)
                                put("insulinType", entry.insulinType)
                                put("units", entry.units)
                                put("timeOffsetMinutes", entry.timeOffsetMinutes)
                                put("timestamp", entry.timestamp)
                                put("isManualRecord", entry.isManualRecord)
                            })
                        }
                        put("insulinEntries", insulinArray)
                    }
                    
                    // Include individual food components if present
                    val components = mealEntry.components
                    if (!components.isNullOrEmpty()) {
                        val componentsArray = org.json.JSONArray()
                        components.forEach { component ->
                            val componentNutrition = component.getTotalNutrition()
                            componentsArray.put(JSONObject().apply {
                                put("name", component.name)
                                put("quantity", component.quantity)
                                put("quantityUnit", component.quantityUnit)
                                
                                // Include barcode if from scanned product
                                component.foodProduct?.barcode?.let { put("barcode", it) }
                                component.foodProduct?.brand?.let { put("brand", it) }
                                
                                // Component nutrition (scaled by quantity)
                                put("nutrition", JSONObject().apply {
                                    put("calories", componentNutrition.calories)
                                    put("carbohydrate", componentNutrition.carbohydrate)
                                    put("protein", componentNutrition.protein)
                                    put("totalFat", componentNutrition.totalFat)
                                    componentNutrition.fiber?.let { put("fiber", it) }
                                    componentNutrition.sugar?.let { put("sugar", it) }
                                    componentNutrition.sugarAlcohols?.let { put("sugarAlcohols", it) }
                                    componentNutrition.sodium?.let { put("sodium", it) }
                                    componentNutrition.saturatedFat?.let { put("saturatedFat", it) }
                                    componentNutrition.transFat?.let { put("transFat", it) }
                                    componentNutrition.cholesterol?.let { put("cholesterol", it) }
                                    componentNutrition.potassium?.let { put("potassium", it) }
                                    componentNutrition.vitaminA?.let { put("vitaminA", it) }
                                    componentNutrition.vitaminC?.let { put("vitaminC", it) }
                                    componentNutrition.calcium?.let { put("calcium", it) }
                                    componentNutrition.iron?.let { put("iron", it) }
                                })
                            })
                        }
                        put("components", componentsArray)
                    }
                }
                
                nutrition = nutritionJson.toString()
            }
            
            val dataPair = DataSyncSelector.PairDeviceStatus(deviceStatus, mealEntry.timestamp)
            
            // Upload using NSClient
            val uploaded = nsClient.nsAdd("devicestatus", dataPair, "MealLogger ${mealEntry.name}")
            if (uploaded) {
                aapsLogger.info(LTag.MEALLOGGER, "Uploaded meal to Nightscout: ${mealEntry.name}")
            } else {
                aapsLogger.error(LTag.MEALLOGGER, "Nightscout rejected meal: ${mealEntry.name}")
            }
            uploaded
        } catch (e: Exception) {
            aapsLogger.error(LTag.MEALLOGGER, "Failed to upload meal to Nightscout", e)
            false
        }
    }
    
    /**
     * Calculate insulin dose for a meal
     */
    private fun calculateInsulinDose(mealEntry: MealEntry) {
        scope.launch {
            val result = calculateInsulinDoseInternal(mealEntry)
            withContext(Dispatchers.Main) {
                rxBus.send(EventInsulinDoseCalculated(result))
            }
        }
    }
    
    /**
     * Internal insulin dose calculation using the formula from system_prompt.md
     */
    private fun calculateInsulinDoseInternal(mealEntry: MealEntry): InsulinDoseResult {
        val adjustedNutrition = mealEntry.getAdjustedNutrition()
        val netCarbs = adjustedNutrition.getNetCarbs()
        val protein = adjustedNutrition.protein
        
        // Get user weight from profile or use default
        val weightLbs = sp.getDouble("user_weight_lbs", 140.0)
        val weightFactor = weightLbs / 140.0
        
        // Formula from system_prompt.md:
        // Protein_Regular = (P_g / 9) × Weight_Factor
        // Carb_Regular = (Net_carbs / 8) × Weight_Factor
        // Carb_Rapid = Carb_Regular × 0.66
        
        val proteinRegular = (protein / 9.0) * weightFactor
        val carbsRegular = (netCarbs / 8.0) * weightFactor
        val carbsRapid = carbsRegular * 0.66
        
        // Option A: All Regular = Protein_Regular + Carb_Regular
        val totalRegularDose = proteinRegular + carbsRegular
        
        // Option B: Rapid portion = Carb_Rapid, Regular portion = Protein_Regular
        val totalRapidDose = carbsRapid
        
        // Calculate correction dose based on current BG, ISF, and target BG
        val correctionData = calculateCorrectionDose()
        
        return InsulinDoseResult(
            mealEntry = mealEntry,
            netCarbs = netCarbs,
            protein = protein,
            carbsRegular = carbsRegular,
            carbsRapid = carbsRapid,
            proteinRegular = proteinRegular,
            totalRegularDose = totalRegularDose,
            totalRapidDose = totalRapidDose,
            currentBgMgdl = correctionData?.currentBgMgdl,
            targetBgMgdl = correctionData?.targetBgMgdl,
            isfMgdl = correctionData?.isfMgdl,
            correctionDose = correctionData?.correctionDose,
            activityAdjustmentNote = null  // TODO: Implement activity adjustment
        )
    }
    
    /**
     * Data class for correction dose calculation result
     */
    private data class CorrectionDoseData(
        val currentBgMgdl: Double,
        val targetBgMgdl: Double,
        val isfMgdl: Double,
        val correctionDose: Double
    )
    
    /**
     * Calculate correction dose based on current BG, ISF, and target BG
     * Formula: Correction = (Current BG - Target BG) / ISF
     * Returns null if current BG data is not available
     */
    private fun calculateCorrectionDose(): CorrectionDoseData? {
        // Try to get current BG from multiple sources
        var currentBgMgdl: Double? = null
        
        // First try glucoseStatusProvider (preferred, has trend data)
        val glucoseStatus = glucoseStatusProvider.glucoseStatusData
        if (glucoseStatus != null && glucoseStatus.glucose > 0) {
            currentBgMgdl = glucoseStatus.glucose
            aapsLogger.debug(LTag.MEALLOGGER, "Got BG from glucoseStatusProvider: $currentBgMgdl")
        }
        
        // Fallback to lastBgData (more reliable for display purposes)
        if (currentBgMgdl == null) {
            val lastBg = lastBgData.lastBg()
            if (lastBg != null && lastBg.recalculated > 0) {
                currentBgMgdl = lastBg.recalculated
                aapsLogger.debug(LTag.MEALLOGGER, "Got BG from lastBgData: $currentBgMgdl")
            }
        }
        
        if (currentBgMgdl == null || currentBgMgdl <= 0) {
            aapsLogger.debug(LTag.MEALLOGGER, "No valid current BG available from any source")
            return null
        }
        
        // Get current profile
        val profile = profileFunction.getProfile()
        if (profile == null) {
            aapsLogger.debug(LTag.MEALLOGGER, "No profile available for correction calculation")
            return null
        }
        
        // Get ISF (Insulin Sensitivity Factor) in mg/dL per unit
        val isfMgdl = profile.getIsfMgdl("MealLoggerPlugin")
        if (isfMgdl <= 0) {
            aapsLogger.debug(LTag.MEALLOGGER, "Invalid ISF: $isfMgdl")
            return null
        }
        
        // Get target BG (use the midpoint of low and high target)
        val targetLowMgdl = profile.getTargetLowMgdl()
        val targetHighMgdl = profile.getTargetHighMgdl()
        val targetBgMgdl = (targetLowMgdl + targetHighMgdl) / 2.0
        
        // Calculate correction dose: (Current BG - Target BG) / ISF
        // Positive if above target, negative if below target
        val correctionDose = (currentBgMgdl - targetBgMgdl) / isfMgdl
        
        aapsLogger.debug(LTag.MEALLOGGER, "Correction dose calculation: currentBG=$currentBgMgdl, targetBG=$targetBgMgdl, ISF=$isfMgdl, correction=$correctionDose")
        
        return CorrectionDoseData(
            currentBgMgdl = currentBgMgdl,
            targetBgMgdl = targetBgMgdl,
            isfMgdl = isfMgdl,
            correctionDose = correctionDose
        )
    }
    
    /**
     * Get favorite meals (persisted), sorted by name ascending (A-Z)
     */
    fun getFavoriteMeals(): List<MealEntry> {
        val json = sp.getString(FAVORITE_MEALS_KEY, "[]")
        return try {
            val jsonArray = org.json.JSONArray(json)
            (0 until jsonArray.length()).mapNotNull { i ->
                deserializeMealEntry(jsonArray.getJSONObject(i))
            }.sortedBy { it.name.lowercase() }
        } catch (e: Exception) {
            aapsLogger.error(LTag.MEALLOGGER, "Error loading favorite meals", e)
            emptyList()
        }
    }

    /**
     * Search favorite meals
     */
    fun searchFavoriteMeals(query: String): List<MealEntry> {
        val allMeals = getFavoriteMeals()
        if (query.isBlank()) return allMeals

        val lowercaseQuery = query.trim().lowercase()
        return allMeals.filter { meal ->
            meal.name.lowercase().contains(lowercaseQuery) ||
                    (meal.notes?.lowercase()?.contains(lowercaseQuery) == true)
        }
    }
    
    /**
     * Get favorite foods (persisted), sorted by name ascending (A-Z)
     */
    fun getFavoriteFoods(): List<FoodProduct> {
        val json = sp.getString(FAVORITE_FOODS_KEY, "[]")
        return try {
            val jsonArray = org.json.JSONArray(json)
            (0 until jsonArray.length()).mapNotNull { i ->
                deserializeFoodProduct(jsonArray.getJSONObject(i))
            }.sortedBy { it.name.lowercase() }
        } catch (e: Exception) {
            aapsLogger.error(LTag.MEALLOGGER, "Error loading favorite foods", e)
            emptyList()
        }
    }

    /**
     * Search favorite foods
     */
    fun searchFavoriteFoods(query: String): List<FoodProduct> {
        val allFoods = getFavoriteFoods()
        if (query.isBlank()) return allFoods

        val lowercaseQuery = query.trim().lowercase()
        return allFoods.filter { food ->
            food.name.lowercase().contains(lowercaseQuery) ||
                    (food.brand?.lowercase()?.contains(lowercaseQuery) == true)
        }
    }
    
    /**
     * Get custom foods (persisted), sorted by name ascending (A-Z)
     */
    fun getCustomFoods(): List<FoodProduct> {
        val json = sp.getString(CUSTOM_FOODS_KEY, "[]")
        return try {
            val jsonArray = org.json.JSONArray(json)
            (0 until jsonArray.length()).mapNotNull { i ->
                deserializeFoodProduct(jsonArray.getJSONObject(i))
            }.sortedBy { it.name.lowercase() }
        } catch (e: Exception) {
            aapsLogger.error(LTag.MEALLOGGER, "Error loading custom foods", e)
            emptyList()
        }
    }

    /**
     * Search custom foods
     */
    fun searchCustomFoods(query: String): List<FoodProduct> {
        val allFoods = getCustomFoods()
        if (query.isBlank()) return allFoods

        val lowercaseQuery = query.trim().lowercase()
        return allFoods.filter { food ->
            food.name.lowercase().contains(lowercaseQuery) ||
                    (food.brand?.lowercase()?.contains(lowercaseQuery) == true)
        }
    }
    
    /**
     * Save a custom food
     */
    fun saveCustomFood(food: FoodProduct) {
        val customFoods = getCustomFoods().toMutableList()
        val existingIndex = customFoods.indexOfFirst { it.barcode == food.barcode }
        if (existingIndex >= 0) {
            customFoods[existingIndex] = food
        } else {
            customFoods.add(0, food)
        }
        saveCustomFoods(customFoods)
        rxBus.send(EventFavoritesChanged())
        aapsLogger.info(LTag.MEALLOGGER, "Custom food saved: ${food.name}")
    }
    
    /**
     * Remove a custom food
     */
    fun removeCustomFood(barcode: String) {
        val customFoods = getCustomFoods().toMutableList()
        customFoods.removeAll { it.barcode == barcode }
        saveCustomFoods(customFoods)
        rxBus.send(EventFavoritesChanged())
    }
    
    private fun saveCustomFoods(foods: List<FoodProduct>) {
        val jsonArray = org.json.JSONArray()
        foods.forEach { food ->
            jsonArray.put(serializeFoodProduct(food))
        }
        sp.putString(CUSTOM_FOODS_KEY, jsonArray.toString())
    }
    
    /**
     * Check if a meal is favorited
     */
    fun isMealFavorited(mealId: String): Boolean {
        return getFavoriteMeals().any { it.id == mealId }
    }
    
    /**
     * Check if a food is favorited
     */
    fun isFoodFavorited(barcode: String): Boolean {
        return getFavoriteFoods().any { it.barcode == barcode }
    }
    
    /**
     * Toggle meal favorite status
     */
    fun toggleMealFavorite(mealEntry: MealEntry): Boolean {
        val favorites = getFavoriteMeals().toMutableList()
        val existing = favorites.find { it.id == mealEntry.id }
        
        return if (existing != null) {
            favorites.remove(existing)
            saveFavoriteMeals(favorites)
            rxBus.send(EventFavoritesChanged())
            false
        } else {
            favorites.add(0, mealEntry.copy(source = MealSource.FAVORITE))
            saveFavoriteMeals(favorites)
            rxBus.send(EventFavoritesChanged())
            true
        }
    }
    
    /**
     * Toggle food favorite status
     */
    fun toggleFoodFavorite(food: FoodProduct): Boolean {
        val favorites = getFavoriteFoods().toMutableList()
        val existing = favorites.find { it.barcode == food.barcode }
        
        return if (existing != null) {
            favorites.remove(existing)
            saveFavoriteFoods(favorites)
            rxBus.send(EventFavoritesChanged())
            false
        } else {
            favorites.add(0, food)
            saveFavoriteFoods(favorites)
            rxBus.send(EventFavoritesChanged())
            true
        }
    }
    
    /**
     * Add meal to favorites
     */
    fun addMealToFavorites(mealEntry: MealEntry) {
        val favorites = getFavoriteMeals().toMutableList()
        val index = favorites.indexOfFirst { it.id == mealEntry.id }
        if (index >= 0) {
            favorites[index] = mealEntry
        } else {
            favorites.add(0, mealEntry)
        }
        saveFavoriteMeals(favorites)
        rxBus.send(EventFavoritesChanged())
    }
    
    /**
     * Add food to favorites
     */
    fun addFoodToFavorites(food: FoodProduct) {
        val favorites = getFavoriteFoods().toMutableList()
        if (!favorites.any { it.barcode == food.barcode }) {
            favorites.add(0, food)
            saveFavoriteFoods(favorites)
            rxBus.send(EventFavoritesChanged())
        }
    }
    
    /**
     * Remove meal from favorites
     */
    fun removeMealFromFavorites(mealId: String) {
        val favorites = getFavoriteMeals().toMutableList()
        favorites.removeAll { it.id == mealId }
        saveFavoriteMeals(favorites)
        rxBus.send(EventFavoritesChanged())
    }
    
    /**
     * Remove food from favorites
     */
    fun removeFoodFromFavorites(barcode: String) {
        val favorites = getFavoriteFoods().toMutableList()
        favorites.removeAll { it.barcode == barcode }
        saveFavoriteFoods(favorites)
        rxBus.send(EventFavoritesChanged())
    }
    
    private fun saveFavoriteMeals(meals: List<MealEntry>) {
        val jsonArray = org.json.JSONArray()
        meals.forEach { meal ->
            jsonArray.put(serializeMealEntry(meal, includeComponents = true))
        }
        sp.putString(FAVORITE_MEALS_KEY, jsonArray.toString())
    }
    
    private fun saveFavoriteFoods(foods: List<FoodProduct>) {
        val jsonArray = org.json.JSONArray()
        foods.forEach { food ->
            jsonArray.put(serializeFoodProduct(food))
        }
        sp.putString(FAVORITE_FOODS_KEY, jsonArray.toString())
    }
    
    private fun serializeMealEntry(meal: MealEntry, includeComponents: Boolean = false): JSONObject {
        return JSONObject().apply {
            put("id", meal.id)
            put("timestamp", meal.timestamp)
            put("name", meal.name)
            meal.barcode?.let { put("barcode", it) }
            put("servingSize", meal.servingSize)
            put("servingUnit", meal.servingUnit)
            put("source", meal.source.name)
            meal.notes?.let { put("notes", it) }
            put("nutrition", serializeNutrition(meal.nutrition))

            if (includeComponents) {
                val components = meal.components
                if (!components.isNullOrEmpty()) {
                    val componentsArray = org.json.JSONArray()
                    components.forEach { component ->
                        componentsArray.put(serializeMealComponent(component))
                    }
                    put("components", componentsArray)
                }
            }
            
            // Serialize insulin entries
            val insulinEntries = meal.insulinEntries
            if (!insulinEntries.isNullOrEmpty()) {
                val insulinArray = org.json.JSONArray()
                insulinEntries.forEach { entry ->
                    insulinArray.put(serializeInsulinEntry(entry))
                }
                put("insulinEntries", insulinArray)
            }
        }
    }
    
    private fun serializeInsulinEntry(entry: InsulinEntry): JSONObject {
        return JSONObject().apply {
            put("id", entry.id)
            put("insulinType", entry.insulinType)
            put("units", entry.units)
            put("timeOffsetMinutes", entry.timeOffsetMinutes)
            put("timestamp", entry.timestamp)
            put("isManualRecord", entry.isManualRecord)
        }
    }
    
    private fun deserializeInsulinEntry(json: JSONObject): InsulinEntry? {
        return try {
            InsulinEntry(
                id = json.optString("id", java.util.UUID.randomUUID().toString()),
                insulinType = json.getString("insulinType"),
                units = json.getDouble("units"),
                timeOffsetMinutes = json.optInt("timeOffsetMinutes", 0),
                timestamp = json.optLong("timestamp", System.currentTimeMillis()),
                isManualRecord = json.optBoolean("isManualRecord", true)
            )
        } catch (e: Exception) {
            aapsLogger.error(LTag.MEALLOGGER, "Error deserializing insulin entry", e)
            null
        }
    }
    
    private fun deserializeMealEntry(json: JSONObject): MealEntry? {
        return try {
            val components: List<MealComponent>? = if (json.has("components")) {
                val arr = json.getJSONArray("components")
                (0 until arr.length()).mapNotNull { i ->
                    deserializeMealComponent(arr.getJSONObject(i))
                }
            } else null
            
            val insulinEntries: List<InsulinEntry>? = if (json.has("insulinEntries")) {
                val arr = json.getJSONArray("insulinEntries")
                (0 until arr.length()).mapNotNull { i ->
                    deserializeInsulinEntry(arr.getJSONObject(i))
                }
            } else null

            MealEntry(
                id = json.getString("id"),
                timestamp = json.getLong("timestamp"),
                name = json.getString("name"),
                barcode = json.optStringOrNull("barcode"),
                servingSize = json.optDouble("servingSize", 1.0),
                servingUnit = json.optString("servingUnit", "serving"),
                source = MealSource.valueOf(json.optString("source", "FAVORITE")),
                notes = json.optStringOrNull("notes"),
                nutrition = deserializeNutrition(json.getJSONObject("nutrition")),
                components = components,
                insulinEntries = insulinEntries
            )
        } catch (e: Exception) {
            aapsLogger.error(LTag.MEALLOGGER, "Error deserializing meal entry", e)
            null
        }
    }

    private fun JSONObject.optStringOrNull(key: String): String? {
        if (!has(key) || isNull(key)) return null
        return optString(key).takeIf { it.isNotBlank() }
    }

    private fun serializeMealComponent(component: MealComponent): JSONObject {
        return JSONObject().apply {
            put("name", component.name)
            put("quantity", component.quantity)
            put("quantityUnit", component.quantityUnit)
            put("nutrition", serializeNutrition(component.nutrition))
            component.foodProduct?.let { put("foodProduct", serializeFoodProduct(it)) }
        }
    }

    private fun deserializeMealComponent(json: JSONObject): MealComponent? {
        return try {
            MealComponent(
                foodProduct = if (json.has("foodProduct")) deserializeFoodProduct(json.getJSONObject("foodProduct")) else null,
                mealEntry = null,
                name = json.getString("name"),
                quantity = json.optDouble("quantity", 1.0),
                quantityUnit = json.optString("quantityUnit", "serving"),
                nutrition = deserializeNutrition(json.getJSONObject("nutrition"))
            )
        } catch (e: Exception) {
            aapsLogger.error(LTag.MEALLOGGER, "Error deserializing meal component", e)
            null
        }
    }
    
    private fun serializeFoodProduct(food: FoodProduct): JSONObject {
        return JSONObject().apply {
            put("barcode", food.barcode)
            put("name", food.name)
            food.brand?.let { put("brand", it) }
            food.imageUrl?.let { put("imageUrl", it) }
            food.servingSize?.let { put("servingSize", it) }
            food.servingSizeGrams?.let { put("servingSizeGrams", it) }
            put("nutrition", serializeNutrition(food.nutrition))
            food.nutritionPer100g?.let { put("nutritionPer100g", serializeNutrition(it)) }
            put("isNutritionPer100g", food.isNutritionPer100g)
            food.ingredients?.let { put("ingredients", it) }
            food.allergens?.let { put("allergens", it) }
            food.nutriScore?.let { put("nutriScore", it) }
            food.dataSource?.let { put("dataSource", it.name) }
        }
    }
    
    private fun deserializeFoodProduct(json: JSONObject): FoodProduct? {
        return try {
            val servingSize = json.optStringOrNull("servingSize")
            val storedServingSizeGrams = if (json.has("servingSizeGrams")) json.getDouble("servingSizeGrams") else null
            val inferredServingSizeGrams = inferServingSizeGrams(servingSize)
            val effectiveServingSizeGrams = when {
                inferredServingSizeGrams != null && (storedServingSizeGrams == null || storedServingSizeGrams <= 0.0) -> inferredServingSizeGrams
                inferredServingSizeGrams != null && storedServingSizeGrams != null && storedServingSizeGrams <= 1.0 && inferredServingSizeGrams >= 10.0 -> inferredServingSizeGrams
                else -> storedServingSizeGrams
            }

            FoodProduct(
                barcode = json.getString("barcode"),
                name = json.getString("name"),
                brand = json.optStringOrNull("brand"),
                imageUrl = json.optStringOrNull("imageUrl"),
                servingSize = servingSize,
                servingSizeGrams = effectiveServingSizeGrams,
                nutrition = deserializeNutrition(json.getJSONObject("nutrition")),
                nutritionPer100g = if (json.has("nutritionPer100g")) deserializeNutrition(json.getJSONObject("nutritionPer100g")) else null,
                isNutritionPer100g = json.optBoolean("isNutritionPer100g", false),
                ingredients = json.optStringOrNull("ingredients"),
                allergens = json.optStringOrNull("allergens"),
                nutriScore = json.optStringOrNull("nutriScore"),
                dataSource = json.optStringOrNull("dataSource")?.let { name -> FoodDataSource.entries.firstOrNull { it.name == name } }
            )
        } catch (e: Exception) {
            aapsLogger.error(LTag.MEALLOGGER, "Error deserializing food product", e)
            null
        }
    }

    private fun inferServingSizeGrams(servingSizeLabel: String?): Double? {
        if (servingSizeLabel.isNullOrBlank()) return null

        val withUnitRegex = """(\d+(?:\.\d+)?)\s*(g|ml|oz|cup|tbsp|tsp)\b""".toRegex(RegexOption.IGNORE_CASE)
        val matches = withUnitRegex.findAll(servingSizeLabel).toList()

        fun convert(value: Double, unitRaw: String): Double {
            return when (unitRaw.lowercase()) {
                "g", "ml" -> value
                "oz" -> value * 28.35
                "cup" -> value * 236.59
                "tbsp" -> value * 14.79
                "tsp" -> value * 4.93
                else -> value
            }
        }

        matches
            .asReversed()
            .firstOrNull { it.groupValues[2].equals("g", ignoreCase = true) || it.groupValues[2].equals("ml", ignoreCase = true) }
            ?.let { match ->
                val value = match.groupValues[1].toDoubleOrNull() ?: return null
                return convert(value, match.groupValues[2])
            }

        matches
            .asReversed()
            .firstOrNull()
            ?.let { match ->
                val value = match.groupValues[1].toDoubleOrNull() ?: return null
                return convert(value, match.groupValues[2])
            }

        return null
    }
    
    private fun serializeNutrition(nutrition: NutritionData): JSONObject {
        return JSONObject().apply {
            put("calories", nutrition.calories)
            put("carbohydrate", nutrition.carbohydrate)
            put("protein", nutrition.protein)
            put("totalFat", nutrition.totalFat)
            nutrition.fiber?.let { put("fiber", it) }
            nutrition.sugar?.let { put("sugar", it) }
            nutrition.sugarAlcohols?.let { put("sugarAlcohols", it) }
            nutrition.sodium?.let { put("sodium", it) }
            nutrition.saturatedFat?.let { put("saturatedFat", it) }
            nutrition.transFat?.let { put("transFat", it) }
            nutrition.cholesterol?.let { put("cholesterol", it) }
            nutrition.potassium?.let { put("potassium", it) }
            nutrition.vitaminA?.let { put("vitaminA", it) }
            nutrition.vitaminC?.let { put("vitaminC", it) }
            nutrition.calcium?.let { put("calcium", it) }
            nutrition.iron?.let { put("iron", it) }
        }
    }
    
    private fun deserializeNutrition(json: JSONObject): NutritionData {
        return NutritionData(
            calories = json.optDouble("calories", 0.0),
            carbohydrate = json.optDouble("carbohydrate", 0.0),
            protein = json.optDouble("protein", 0.0),
            totalFat = json.optDouble("totalFat", 0.0),
            fiber = if (json.has("fiber")) json.getDouble("fiber") else null,
            sugar = if (json.has("sugar")) json.getDouble("sugar") else null,
            sugarAlcohols = if (json.has("sugarAlcohols")) json.getDouble("sugarAlcohols") else null,
            sodium = if (json.has("sodium")) json.getDouble("sodium") else null,
            saturatedFat = if (json.has("saturatedFat")) json.getDouble("saturatedFat") else null,
            transFat = if (json.has("transFat")) json.getDouble("transFat") else null,
            cholesterol = if (json.has("cholesterol")) json.getDouble("cholesterol") else null,
            potassium = if (json.has("potassium")) json.getDouble("potassium") else null,
            vitaminA = if (json.has("vitaminA")) json.getDouble("vitaminA") else null,
            vitaminC = if (json.has("vitaminC")) json.getDouble("vitaminC") else null,
            calcium = if (json.has("calcium")) json.getDouble("calcium") else null,
            iron = if (json.has("iron")) json.getDouble("iron") else null
        )
    }
    
    // ================== Recent Meals ==================
    
    /**
     * Get recent meals (up to MAX_RECENT_MEALS), sorted by timestamp descending (newest first)
     */
    fun getRecentMeals(): List<MealEntry> {
        val json = sp.getString(RECENT_MEALS_KEY, "[]")
        return try {
            val jsonArray = org.json.JSONArray(json)
            (0 until jsonArray.length()).mapNotNull { i ->
                deserializeMealEntry(jsonArray.getJSONObject(i))
            }.sortedByDescending { it.timestamp }
        } catch (e: Exception) {
            aapsLogger.error(LTag.MEALLOGGER, "Error loading recent meals", e)
            emptyList()
        }
    }

    /**
     * Search recent meals
     */
    fun searchRecentMeals(query: String): List<MealEntry> {
        val allMeals = getRecentMeals()
        if (query.isBlank()) return allMeals

        val lowercaseQuery = query.trim().lowercase()
        return allMeals.filter { meal ->
            meal.name.lowercase().contains(lowercaseQuery) ||
                    (meal.notes?.lowercase()?.contains(lowercaseQuery) == true)
        }
    }
    
    /**
     * Add meal to recent meals list (called after logging)
     */
    fun addToRecentMeals(mealEntry: MealEntry) {
        val recentMeals = getRecentMeals().toMutableList()
        
        // Remove if already exists (will be re-added at top)
        recentMeals.removeAll { it.id == mealEntry.id }
        
        // Add at the beginning
        recentMeals.add(0, mealEntry)
        
        // Keep only MAX_RECENT_MEALS
        val trimmed = recentMeals.take(MAX_RECENT_MEALS)
        
        saveRecentMeals(trimmed)
        rxBus.send(EventRecentMealsUpdated(trimmed))
    }
    
    /**
     * Update an existing meal in recent meals
     */
    fun updateRecentMeal(mealEntry: MealEntry) {
        val recentMeals = getRecentMeals().toMutableList()
        val index = recentMeals.indexOfFirst { it.id == mealEntry.id }
        if (index >= 0) {
            recentMeals[index] = mealEntry
            saveRecentMeals(recentMeals)
            rxBus.send(EventRecentMealsUpdated(recentMeals))
        }
    }
    
    private fun saveRecentMeals(meals: List<MealEntry>) {
        val jsonArray = org.json.JSONArray()
        meals.forEach { meal ->
            jsonArray.put(serializeMealEntry(meal, includeComponents = true))
        }
        sp.putString(RECENT_MEALS_KEY, jsonArray.toString())
    }
    
    /** Update the same local meal record; never create a remote duplicate. */
    fun updateMeal(mealEntry: MealEntry, callback: ((Boolean, String?) -> Unit)? = null) {
        scope.launch {
            try {
                importRecentMeals()
                journalMutex.withLock {
                    check(localJournal.find(mealEntry.id)?.type == "meal") { "Meal not found in local journal" }
                    localJournal.save(JournalEvent(mealEntry.id, "meal", mealEntry.timestamp, serializeMealEntry(mealEntry, true)))
                }
                try {
                    updateRecentMeal(mealEntry)
                } catch (e: Exception) {
                    aapsLogger.error(LTag.MEALLOGGER, "Meal updated, but recent-meal shortcut could not be updated", e)
                }
                withContext(Dispatchers.Main) {
                    rxBus.send(EventMealUpdated(mealEntry, true))
                    rxBus.send(EventMealLoggerStatus("Meal updated on this phone", true))
                    callback?.invoke(true, null)
                }
            } catch (e: Exception) {
                aapsLogger.error(LTag.MEALLOGGER, "Error updating meal", e)
                withContext(Dispatchers.Main) {
                    rxBus.send(EventMealUpdated(mealEntry, false, e.message))
                    rxBus.send(EventMealLoggerStatus("Error: ${e.message}", false))
                    callback?.invoke(false, e.message)
                }
            }
        }
    }
    
    /**
     * Get suggested insulin doses for a meal (used to prepopulate dialog)
     * Returns (totalRegularDose, rapidDose, proteinRegular) - all 3 values needed for display
     */
    fun getSuggestedInsulinDoses(mealEntry: MealEntry): Triple<Double, Double, Double> {
        val result = calculateInsulinDoseInternal(mealEntry)
        // Returns (Option A / Total Regular dose, Rapid dose for Option B, Protein Regular for Option B)
        return Triple(result.totalRegularDose, result.totalRapidDose, result.proteinRegular)
    }
    
    /**
     * Get full insulin dose calculation result including correction dose
     * This provides all the information needed for detailed display
     */
    fun getFullInsulinDoseResult(mealEntry: MealEntry): InsulinDoseResult {
        return calculateInsulinDoseInternal(mealEntry)
    }
    
    /**
     * Get the current blood glucose in display units (mg/dL or mmol/L depending on user preference)
     */
    fun getCurrentBgInDisplayUnits(): Double? {
        // Try glucoseStatusProvider first
        val glucoseStatus = glucoseStatusProvider.glucoseStatusData
        if (glucoseStatus != null && glucoseStatus.glucose > 0) {
            return profileUtil.fromMgdlToUnits(glucoseStatus.glucose)
        }
        // Fallback to lastBgData
        val lastBg = lastBgData.lastBg()
        if (lastBg != null && lastBg.recalculated > 0) {
            return profileUtil.fromMgdlToUnits(lastBg.recalculated)
        }
        return null
    }
    
    /**
     * Check if the user is using mmol/L units
     */
    fun isUserUsingMmolL(): Boolean {
        return profileFunction.getUnits() == app.aaps.core.data.model.GlucoseUnit.MMOL
    }
}
