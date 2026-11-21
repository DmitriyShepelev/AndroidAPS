package app.aaps.plugins.automation.actions

import android.widget.LinearLayout
import androidx.annotation.DrawableRes
import app.aaps.core.data.aps.ApsMode
import app.aaps.core.data.ue.Sources
import app.aaps.core.interfaces.aps.Loop
import app.aaps.core.interfaces.constraints.ConstraintsChecker
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.logging.UserEntryLogger
import app.aaps.core.interfaces.pump.PumpEnactResult
import app.aaps.core.interfaces.queue.Callback
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventPreferenceChange
import app.aaps.core.interfaces.rx.events.EventRefreshOverview
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.Preferences
import app.aaps.core.keys.StringKey
import app.aaps.core.utils.JsonHelper
import app.aaps.plugins.automation.R
import app.aaps.plugins.automation.elements.InputEnum
import app.aaps.plugins.automation.elements.LabelWithElement
import app.aaps.plugins.automation.elements.LayoutBuilder
import app.aaps.plugins.automation.services.ApsModeChangeTracker
import dagger.android.HasAndroidInjector
import org.json.JSONObject
import javax.inject.Inject

/** Switches the loop between Closed, Open and LGS mode, honoring objective/safety constraints. */
class ActionSetApsMode(injector: HasAndroidInjector) : Action(injector) {

    @Inject lateinit var loop: Loop
    @Inject lateinit var preferences: Preferences
    @Inject lateinit var constraintChecker: ConstraintsChecker
    @Inject lateinit var rxBus: RxBus
    @Inject lateinit var uel: UserEntryLogger
    @Inject lateinit var apsModeChangeTracker: ApsModeChangeTracker
    @Inject lateinit var dateUtil: DateUtil

    var apsMode: InputEnum<ApsMode> = InputEnum(rh, selectableModes, ApsMode.CLOSED) { label(it) }

    override fun friendlyName(): Int = R.string.set_aps_mode
    override fun shortDescription(): String = rh.gs(R.string.set_aps_mode_to, label(apsMode.value))
    @DrawableRes override fun icon(): Int = when (apsMode.value) {
        ApsMode.OPEN -> app.aaps.core.ui.R.drawable.ic_loop_open
        ApsMode.LGS  -> app.aaps.core.ui.R.drawable.ic_loop_lgs
        else         -> app.aaps.core.objects.R.drawable.ic_loop_closed
    }

    override fun doAction(callback: Callback) {
        // Fast path: don't wait for the loop's lock (held during loop runs) when nothing needs to change
        if (ApsMode.fromString(preferences.get(StringKey.LoopApsMode)) == apsMode.value) {
            callback.result(instantiator.providePumpEnactResult().success(true).comment(R.string.alreadyset)).run()
            return
        }
        // Hold the loop's lock (also taken by handleApsModeChange) so a manual change can't complete
        // between the checks below and our preference write.
        val result = synchronized(loop) { apply() }
        callback.result(result).run()
    }

    private fun apply(): PumpEnactResult {
        val requested = apsMode.value
        val previous = preferences.get(StringKey.LoopApsMode)
        if (ApsMode.fromString(previous) == requested)
            return instantiator.providePumpEnactResult().success(true).comment(R.string.alreadyset)
        // Never race or immediately undo a manual mode change (it may complete between trigger check and here)
        val now = dateUtil.now()
        if (apsModeChangeTracker.isManualChangePending(now) || now - apsModeChangeTracker.lastManualChange(now) < MANUAL_CHANGE_GRACE_MILLIS) {
            aapsLogger.debug(LTag.AUTOMATION, "Not changing APS mode to $requested: manual change pending or just made")
            return instantiator.providePumpEnactResult().success(false).comment(R.string.aps_mode_manual_change)
        }
        // SafetyPlugin rejects closed loop while the stored mode is OPEN, so constraints
        // must be evaluated with the requested mode in place; revert if not allowed.
        preferences.put(StringKey.LoopApsMode, requested.name)
        val allowed = when (requested) {
            ApsMode.CLOSED -> constraintChecker.isClosedLoopAllowed()
            ApsMode.LGS    -> constraintChecker.isLgsAllowed()
            else           -> null
        }
        if (allowed?.value() == false) {
            preferences.put(StringKey.LoopApsMode, previous)
            aapsLogger.warn(LTag.AUTOMATION, "APS mode $requested not allowed: ${allowed.getReasons()}")
            return instantiator.providePumpEnactResult().success(false)
                .comment(rh.gs(R.string.aps_mode_not_allowed, label(requested), allowed.getMostLimitedReasons()))
        }
        val userAction = when (requested) {
            ApsMode.CLOSED -> app.aaps.core.data.ue.Action.CLOSED_LOOP_MODE
            ApsMode.LGS    -> app.aaps.core.data.ue.Action.LGS_LOOP_MODE
            else           -> app.aaps.core.data.ue.Action.OPEN_LOOP_MODE
        }
        uel.log(userAction, Sources.Automation, title)
        // Same as LoopDialog: event carries a label, not the preference key, so LoopPlugin doesn't handle the change twice
        rxBus.send(EventPreferenceChange(label(requested)))
        loop.handleApsModeChange("$INITIATOR_PREFIX${requested.name}")
        rxBus.send(EventRefreshOverview("ActionSetApsMode"))
        return instantiator.providePumpEnactResult().success(true).comment(app.aaps.core.ui.R.string.ok)
    }

    override fun generateDialog(root: LinearLayout) {
        LayoutBuilder()
            .add(LabelWithElement(rh, rh.gs(app.aaps.core.ui.R.string.aps_mode_title) + ": ", "", apsMode))
            .build(root)
    }

    override fun hasDialog(): Boolean = true

    override fun toJSON(): String =
        JSONObject()
            .put("type", this.javaClass.simpleName)
            .put("data", JSONObject().put("apsMode", apsMode.value.name))
            .toString()

    override fun fromJSON(data: String): Action {
        apsMode.value = ApsMode.fromString(JsonHelper.safeGetString(JSONObject(data), "apsMode"))
            .takeIf { it in selectableModes } ?: ApsMode.CLOSED
        return this
    }

    override fun isValid(): Boolean = apsMode.value in selectableModes

    private fun label(mode: ApsMode): String =
        when (mode) {
            ApsMode.OPEN -> rh.gs(app.aaps.core.ui.R.string.openloop)
            ApsMode.LGS  -> rh.gs(app.aaps.core.ui.R.string.lowglucosesuspend)
            else         -> rh.gs(app.aaps.core.ui.R.string.closedloop)
        }

    companion object {

        /** Initiator passed to Loop.handleApsModeChange; lets automation tell its own changes from manual ones. */
        const val INITIATOR_PREFIX = "Automation:ApsModeChange:"
        const val MANUAL_CHANGE_GRACE_MILLIS = 60_000L
        private val selectableModes = listOf(ApsMode.CLOSED, ApsMode.OPEN, ApsMode.LGS)
    }
}
