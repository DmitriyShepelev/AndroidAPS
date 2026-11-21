package app.aaps.plugins.automation.triggers

import android.widget.LinearLayout
import app.aaps.core.data.time.T
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.rx.weardata.EventData.ActionSleepState.SleepState
import app.aaps.core.utils.JsonHelper
import app.aaps.plugins.automation.R
import app.aaps.plugins.automation.elements.InputDuration
import app.aaps.plugins.automation.elements.InputEnum
import app.aaps.plugins.automation.elements.LabelWithElement
import app.aaps.plugins.automation.elements.LayoutBuilder
import app.aaps.plugins.automation.elements.StaticLabel
import app.aaps.plugins.automation.services.ApsModeChangeTracker
import app.aaps.plugins.automation.services.SleepStateContainer
import dagger.android.HasAndroidInjector
import org.json.JSONObject
import java.util.Optional
import javax.inject.Inject

/**
 * Fires when the watch reports the user has been in the selected sleep state for at least [minDuration].
 * Never fires when the last report from the watch is older than [STALE_AFTER_MILLIS], or when the user
 * changed APS mode manually during the current sleep/wake period (the manual choice wins until the state changes).
 */
class TriggerSleepState(injector: HasAndroidInjector) : Trigger(injector) {

    @Inject lateinit var sleepStateContainer: SleepStateContainer
    @Inject lateinit var apsModeChangeTracker: ApsModeChangeTracker

    var sleepState: InputEnum<SleepState> = InputEnum(rh, SleepState.entries, SleepState.ASLEEP) { label(it) }
    var minDuration: InputDuration = InputDuration(15, InputDuration.TimeUnit.MINUTES)

    fun setValue(state: SleepState, minutes: Int): TriggerSleepState {
        sleepState.value = state
        minDuration.setMinutes(minutes)
        return this
    }

    override fun shouldRun(): Boolean {
        val current = sleepStateContainer.state
        val now = dateUtil.now()
        val ready = when {
            current == null                                  -> false
            now - current.lastUpdate > STALE_AFTER_MILLIS    -> false
            current.state != sleepState.value                -> false
            now - current.since < T.mins(minDuration.getMinutes().toLong()).msecs() -> false
            apsModeChangeTracker.isManualChangePending(now)  -> false
            apsModeChangeTracker.lastManualChange(now) >= current.since -> false
            else                                             -> true
        }
        aapsLogger.debug(LTag.AUTOMATION, "${if (ready) "Ready" else "NOT ready"} for execution: ${friendlyDescription()} current: $current")
        return ready
    }

    override fun dataJSON(): JSONObject =
        JSONObject()
            .put("state", sleepState.value.name)
            .put("minutes", minDuration.getMinutes())

    override fun fromJSON(data: String): Trigger {
        val d = JSONObject(data)
        sleepState.value = SleepState.valueOf(JsonHelper.safeGetString(d, "state", SleepState.ASLEEP.name))
        minDuration.setMinutes(JsonHelper.safeGetInt(d, "minutes", 15))
        return this
    }

    override fun friendlyName(): Int = R.string.triggerSleepState

    override fun friendlyDescription(): String =
        rh.gs(R.string.triggerSleepStateDesc, label(sleepState.value), minDuration.getMinutes())

    override fun icon(): Optional<Int> = Optional.of(R.drawable.ic_bedtime)

    override fun duplicate(): Trigger = TriggerSleepState(injector).setValue(sleepState.value, minDuration.getMinutes())

    override fun generateDialog(root: LinearLayout) {
        LayoutBuilder()
            .add(StaticLabel(rh, R.string.triggerSleepState, this))
            .add(sleepState)
            .add(LabelWithElement(rh, rh.gs(R.string.sleep_state_for_at_least) + ": ", rh.gs(app.aaps.core.interfaces.R.string.unit_minutes), minDuration))
            .build(root)
    }

    private fun label(state: SleepState): String =
        when (state) {
            SleepState.ASLEEP -> rh.gs(R.string.sleep_state_asleep)
            SleepState.AWAKE  -> rh.gs(R.string.sleep_state_awake)
        }

    companion object {

        /** The watch re-sends its state every 15 min; tolerate a few missed reports. */
        const val STALE_AFTER_MILLIS = 50 * 60 * 1000L
    }
}
