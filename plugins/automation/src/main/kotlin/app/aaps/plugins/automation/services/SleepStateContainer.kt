package app.aaps.plugins.automation.services

import app.aaps.core.interfaces.rx.weardata.EventData.ActionSleepState
import app.aaps.core.interfaces.rx.weardata.EventData.ActionSleepState.SleepState
import app.aaps.core.keys.Preferences
import app.aaps.plugins.automation.keys.AutomationStringKey
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/** Last sleep state reported by the watch, persisted so it survives app restarts. */
@Singleton
class SleepStateContainer @Inject constructor(private val preferences: Preferences) {

    /**
     * @param since when the watch detected [state]
     * @param lastUpdate when the phone last received a report (phone clock)
     */
    data class State(val state: SleepState, val since: Long, val lastUpdate: Long)

    private var cached: State? = null
    private var loaded = false

    val state: State?
        @Synchronized get() {
            if (!loaded) {
                cached = load()
                loaded = true
            }
            return cached
        }

    @Synchronized
    fun update(event: ActionSleepState, now: Long) {
        // Watch and phone clocks may differ: use the watch-measured duration, anchored to phone time.
        val heldFor = (event.timestamp - event.stateChangeTime).coerceAtLeast(0L)
        val newState = State(event.state, now - heldFor, now)
        cached = newState
        loaded = true
        preferences.put(
            AutomationStringKey.AutomationSleepState,
            JSONObject()
                .put("state", newState.state.name)
                .put("since", newState.since)
                .put("lastUpdate", newState.lastUpdate)
                .toString()
        )
    }

    private fun load(): State? =
        try {
            preferences.get(AutomationStringKey.AutomationSleepState).takeIf { it.isNotEmpty() }?.let {
                val json = JSONObject(it)
                State(SleepState.valueOf(json.getString("state")), json.getLong("since"), json.getLong("lastUpdate"))
            }
        } catch (_: Exception) {
            null
        }
}
