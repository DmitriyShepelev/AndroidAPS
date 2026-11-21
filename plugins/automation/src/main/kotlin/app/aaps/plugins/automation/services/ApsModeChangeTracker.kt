package app.aaps.plugins.automation.services

import app.aaps.core.interfaces.rx.events.EventApsModeChange
import app.aaps.core.keys.Preferences
import app.aaps.plugins.automation.actions.ActionSetApsMode
import app.aaps.plugins.automation.keys.AutomationStringKey
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Tracks APS mode changes not made by Automation so automated mode switching can yield to them.
 * Fed synchronously from the loop's [EventApsModeChange] so there is no window where a manual
 * change is in flight or confirmed but not yet visible here.
 */
@Singleton
class ApsModeChangeTracker @Inject constructor(private val preferences: Preferences) {

    /** Request time of a manual change still being applied (e.g. waiting for temp basal cancellation); 0 if none. Not persisted. */
    private var pendingSince = 0L

    private var lastManual: Long = -1L

    /** Value of [lastManual] before a timed-out pending change was assumed confirmed; restored if it fails late. */
    private var beforeTimeout: Long? = null

    /**
     * Whether a manual change is still being applied. The command queue may drop a queued cancellation without
     * calling back; the requested mode is already stored and used by the loop, so after [PENDING_TIMEOUT_MILLIS]
     * the change is treated as confirmed at its request time.
     */
    @Synchronized
    fun isManualChangePending(now: Long): Boolean {
        if (pendingSince > 0 && now - pendingSince > PENDING_TIMEOUT_MILLIS) {
            beforeTimeout = storedLastManual()
            recordManual(pendingSince)
            pendingSince = 0
        }
        return pendingSince > 0
    }

    /** Time (phone clock) of the last confirmed APS mode change not made by Automation; 0 if none. */
    @Synchronized
    fun lastManualChange(now: Long): Long {
        isManualChangePending(now)
        return storedLastManual()
    }

    private fun storedLastManual(): Long {
        if (lastManual < 0) lastManual = runCatching { preferences.get(AutomationStringKey.AutomationLastManualApsModeChange).toLong() }.getOrDefault(0L)
        return lastManual
    }

    @Synchronized
    fun onApsModeChange(event: EventApsModeChange, now: Long) {
        val manual = !event.initiator.startsWith(ActionSetApsMode.INITIATOR_PREFIX)
        when (event.status) {
            // A newer request supersedes any pending one, so pending reflects the latest request only
            EventApsModeChange.Status.REQUESTED -> {
                pendingSince = if (manual) now else 0
                beforeTimeout = null
            }

            EventApsModeChange.Status.FAILED    -> {
                pendingSince = 0
                // A change assumed confirmed after timing out actually failed: undo that assumption
                if (manual) beforeTimeout?.let { recordManual(it) }
                beforeTimeout = null
            }

            EventApsModeChange.Status.CONFIRMED -> {
                pendingSince = 0
                beforeTimeout = null
                if (manual) recordManual(now)
            }
        }
    }

    private fun recordManual(time: Long) {
        lastManual = time
        preferences.put(AutomationStringKey.AutomationLastManualApsModeChange, time.toString())
    }

    companion object {

        const val PENDING_TIMEOUT_MILLIS = 15 * 60 * 1000L
    }
}
