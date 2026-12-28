package app.aaps.pump.omnipod.dash

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.notifications.Notification
import app.aaps.core.interfaces.objects.Instantiator
import app.aaps.core.interfaces.profile.Profile
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.pump.DetailedBolusInfo
import app.aaps.core.interfaces.pump.PumpEnactResult
import app.aaps.core.interfaces.pump.PumpSync
import app.aaps.core.interfaces.queue.CommandQueue
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.AapsSchedulers
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventDismissNotification
import app.aaps.core.interfaces.sharedPreferences.SP
import app.aaps.core.interfaces.ui.UiInteraction
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.interfaces.utils.DecimalFormatter
import app.aaps.core.interfaces.utils.fabric.FabricPrivacy
import app.aaps.pump.omnipod.common.definition.OmnipodCommandType
import app.aaps.pump.omnipod.common.queue.command.CommandPlayTestBeep
import app.aaps.pump.omnipod.dash.driver.OmnipodDashManager
import app.aaps.pump.omnipod.dash.driver.event.PodEvent
import app.aaps.pump.omnipod.dash.driver.pod.definition.ActivationProgress
import app.aaps.pump.omnipod.dash.driver.pod.definition.BeepType
import app.aaps.pump.omnipod.dash.driver.pod.response.ResponseType
import app.aaps.pump.omnipod.dash.driver.pod.state.CommandConfirmed
import app.aaps.pump.omnipod.dash.driver.pod.state.OmnipodDashPodStateManager
import app.aaps.pump.omnipod.dash.history.DashHistory
import app.aaps.pump.omnipod.dash.history.data.HistoryRecord
import app.aaps.pump.omnipod.dash.history.data.InitialResult
import app.aaps.pump.omnipod.dash.history.data.ResolvedResult
import app.aaps.pump.omnipod.dash.history.database.DashHistoryDatabase
import io.reactivex.rxjava3.core.Completable
import io.reactivex.rxjava3.core.Maybe
import io.reactivex.rxjava3.core.Observable
import io.reactivex.rxjava3.core.Single
import io.reactivex.rxjava3.subjects.PublishSubject
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Answers
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.Mockito
import org.mockito.Mockito.`when`
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertSame

class OmnipodDashPumpPluginTest {

    private val manager = Mockito.mock(OmnipodDashManager::class.java)
    private val activeCommand = OmnipodDashPodStateManager.ActiveCommand(1, 1, 0, 1L, null, null, null, null)
    private var currentActiveCommand: OmnipodDashPodStateManager.ActiveCommand? = activeCommand
    private var trackActiveCommands = false
    private var lastHistoryId = 0L
    private var confirmation: Maybe<CommandConfirmed> = Maybe.empty()
    private var tempBasalActive = false
    private val podState = Mockito.mock(OmnipodDashPodStateManager::class.java) { invocation ->
        when (invocation.method.name) {
            "getActiveCommand"       -> currentActiveCommand
            "getTempBasalActive"      -> tempBasalActive
            "observeNoActiveCommand" -> Completable.complete()
            "createActiveCommand"    ->
                if (trackActiveCommands) Single.fromCallable {
                    OmnipodDashPodStateManager.ActiveCommand(1, 1, 0, invocation.arguments[0] as Long, null, null, null, null)
                        .also { currentActiveCommand = it }
                }
                else Single.just(activeCommand)

            "updateActiveCommand"    -> confirmation
            else                     -> Answers.RETURNS_DEFAULTS.answer(invocation)
        }
    }
    private val history = Mockito.mock(DashHistory::class.java) { invocation ->
        when (invocation.method.name) {
            "createRecord"    -> if (trackActiveCommands) Single.fromCallable { ++lastHistoryId } else Single.just(1L)
            "updateFromState" -> Completable.complete()
            "getById"         -> HistoryRecord(1L, 0L, 0L, OmnipodCommandType.PLAY_TEST_BEEP, InitialResult.SENT, null, null, ResolvedResult.SUCCESS, null)
            else              -> Answers.RETURNS_DEFAULTS.answer(invocation)
        }
    }
    private val pumpSync = Mockito.mock(PumpSync::class.java)
    private val instantiator = Mockito.mock(Instantiator::class.java)
    private val rh = Mockito.mock(ResourceHelper::class.java)
    private val sp = Mockito.mock(SP::class.java)
    private val rxBus = Mockito.mock(RxBus::class.java)
    private val dateUtil = Mockito.mock(DateUtil::class.java)
    private val uiInteraction = Mockito.mock(UiInteraction::class.java)
    private val successResult = Mockito.mock(PumpEnactResult::class.java, Answers.RETURNS_SELF)
    private val failureResult = Mockito.mock(PumpEnactResult::class.java, Answers.RETURNS_SELF)
    private lateinit var plugin: OmnipodDashPumpPlugin

    @BeforeEach
    fun setUp() {
        `when`(pumpSync.expectedPumpState()).thenReturn(PumpSync.PumpState(null, null, null, null, ""))
        `when`(instantiator.providePumpEnactResult()).thenReturn(successResult, failureResult)
        `when`(rh.gs(anyInt())).thenReturn("uncertain command")
        plugin = OmnipodDashPumpPlugin(
            manager, podState, sp, Mockito.mock(ProfileFunction::class.java),
            history, pumpSync, rxBus, Mockito.mock(AapsSchedulers::class.java),
            Mockito.mock(FabricPrivacy::class.java), dateUtil, uiInteraction,
            Mockito.mock(DecimalFormatter::class.java), instantiator, Mockito.mock(AAPSLogger::class.java),
            rh, Mockito.mock(CommandQueue::class.java), Mockito.mock(DashHistoryDatabase::class.java)
        )
    }

    @Test
    fun commandErrorAfterUnconfirmedReconciliationIsNotSuccess() {
        val error = IllegalStateException("transport failure")
        `when`(manager.playBeep(BeepType.LONG_SINGLE_BEEP)).thenReturn(Observable.error(error))

        val result = plugin.executeCustomCommand(CommandPlayTestBeep())

        assertSame(failureResult, result)
        assertSame(error, activeCommand.sendError)
        verify(history).updateFromState(podState)
        verify(podState).updateActiveCommand()
    }

    @Test
    fun commandErrorAfterPositiveConfirmationIsNotSuccess() {
        confirmation = Maybe.just(CommandConfirmed(activeCommand, true))
        val error = IllegalStateException("response lost")
        `when`(manager.playBeep(BeepType.LONG_SINGLE_BEEP)).thenReturn(Observable.error(error))

        assertSame(failureResult, plugin.executeCustomCommand(CommandPlayTestBeep()))
        verify(history).getById(1L)
    }

    @Test
    fun successfulCommandStillReturnsSuccess() {
        `when`(manager.playBeep(BeepType.LONG_SINGLE_BEEP)).thenReturn(Observable.empty())

        assertSame(successResult, plugin.executeCustomCommand(CommandPlayTestBeep()))
    }

    @Test
    fun cancelTempBasalErrorRetainsUncertainCommandNotification() {
        tempBasalActive = true
        `when`(manager.stopTempBasal(false)).thenReturn(Observable.error(IllegalStateException("transport failure")))

        assertSame(failureResult, plugin.cancelTempBasal(false))
        verify(uiInteraction).addNotificationWithSound(
            Notification.OMNIPOD_TBR_ALERTS, "uncertain command", Notification.URGENT, null
        )
    }

    @Test
    fun replacingTempBasalDoesNotFlagConfirmedCancelAsUncertain() {
        trackActiveCommands = true
        confirmation = Maybe.defer {
            val active = currentActiveCommand
            if (active?.historyId == 1L) {
                currentActiveCommand = null
                Maybe.just(CommandConfirmed(active, true))
            } else Maybe.empty()
        }
        `when`(rh.gs(R.string.cancelling_temp_basal_might_have_failed)).thenReturn("cancel uncertain")
        val podResponse = PublishSubject.create<PodEvent>()
        `when`(manager.stopTempBasal(false)).thenReturn(podResponse)
        `when`(manager.setTempBasal(0.0, 30.toShort(), false)).thenReturn(Observable.empty())
        // Like a real BLE response: complete the cancel on another thread once the caller is blocked waiting for it.
        // The rest of the chain, including the cancel's doFinally, then runs on that thread; join() awaits it.
        val caller = Thread.currentThread()
        val pod = thread {
            val deadline = System.currentTimeMillis() + 10_000
            while ((!podResponse.hasObservers() || caller.state != Thread.State.WAITING) && System.currentTimeMillis() < deadline) Thread.sleep(1)
            podResponse.onComplete()
        }

        plugin.setTempBasalAbsolute(0.0, 30, Mockito.mock(Profile::class.java), false, PumpSync.TemporaryBasalType.NORMAL)
        pod.join()

        verify(podState).createActiveCommand(Mockito.eq(2L), Mockito.isNull(), Mockito.any(), Mockito.isNull())
        verify(uiInteraction, never()).addNotificationWithSound(
            Notification.OMNIPOD_TBR_ALERTS, "cancel uncertain", Notification.URGENT, null
        )
    }

    @Test
    fun replacingTempBasalStillFlagsUnconfirmedCancel() {
        trackActiveCommands = true
        `when`(rh.gs(R.string.cancelling_temp_basal_might_have_failed)).thenReturn("cancel uncertain")
        `when`(manager.stopTempBasal(false)).thenReturn(Observable.error(IllegalStateException("transport failure")))
        `when`(manager.setTempBasal(0.0, 30.toShort(), false)).thenReturn(Observable.empty())

        plugin.setTempBasalAbsolute(0.0, 30, Mockito.mock(Profile::class.java), false, PumpSync.TemporaryBasalType.NORMAL)

        assertEquals(1L, currentActiveCommand?.historyId)
        verify(uiInteraction).addNotificationWithSound(
            Notification.OMNIPOD_TBR_ALERTS, "cancel uncertain", Notification.URGENT, null
        )
    }

    @Test
    fun statusReadWithoutActiveCommandSkipsReconciliation() {
        currentActiveCommand = null
        `when`(manager.getStatus(ResponseType.StatusResponseType.DEFAULT_STATUS_RESPONSE)).thenReturn(Observable.empty())

        plugin.getPumpStatus("REQUESTED BY USER")

        verify(manager).getStatus(ResponseType.StatusResponseType.DEFAULT_STATUS_RESPONSE)
        verify(history, never()).updateFromState(podState)
        verify(podState, never()).updateActiveCommand()
    }

    @Test
    fun canceledBolusWithCommandErrorDoesNotReportSuccess() {
        val result = Mockito.mock(PumpEnactResult::class.java, Answers.RETURNS_SELF)
        `when`(instantiator.providePumpEnactResult()).thenReturn(result)
        `when`(podState.activationProgress).thenReturn(ActivationProgress.COMPLETED)
        `when`(manager.bolus(1.0, false, false)).thenReturn(Observable.empty())
        plugin.bolusCanceled = true

        assertSame(result, plugin.deliverTreatment(DetailedBolusInfo().apply { insulin = 1.0 }))
        verify(result).success(false)
    }

    private fun at(day: Int, hour: Int, minute: Int = 0) = ZonedDateTime.of(2026, 1, day, hour, minute, 0, 0, ZoneId.of("UTC"))

    private fun runningPod(expiry: ZonedDateTime, activationTime: Long = 1L, enabled: Boolean = true, reminderHour: Int = 21) {
        `when`(sp.getBoolean(R.string.key_omnipod_dash_overnight_expiration_reminder_enabled, true)).thenReturn(enabled)
        `when`(sp.getInt(R.string.key_omnipod_dash_overnight_expiration_reminder_hour, 21)).thenReturn(reminderHour)
        `when`(sp.getInt(R.string.key_omnipod_dash_overnight_expiration_wake_hour, 8)).thenReturn(8)
        `when`(dateUtil.dateAndTimeString(expiry.toInstant().toEpochMilli())).thenReturn("expiry")
        `when`(dateUtil.dateAndTimeString(expiry.plusHours(8).toInstant().toEpochMilli())).thenReturn("shutdown")
        `when`(rh.gs(R.string.omnipod_dash_overnight_expiration_reminder, "expiry", "shutdown")).thenReturn("replace pod")
        `when`(podState.isPodRunning).thenReturn(true)
        `when`(podState.uniqueId).thenReturn(4241L)
        `when`(podState.activationTime).thenReturn(activationTime)
        `when`(podState.expiry).thenReturn(expiry)
    }

    private fun verifyReminders(count: Int) =
        verify(uiInteraction, times(count)).addNotificationWithSound(
            Notification.OMNIPOD_POD_EXPIRES_OVERNIGHT, "replace pod", Notification.NORMAL, null
        )

    private fun dismissals() = Mockito.mockingDetails(rxBus).invocations
        .count { (it.arguments.firstOrNull() as? EventDismissNotification)?.id == Notification.OMNIPOD_POD_EXPIRES_OVERNIGHT }

    @Test
    fun overnightReminderWaitsForEveningAndShowsOncePerPod() {
        runningPod(expiry = at(2, 3))

        plugin.updateOvernightExpirationReminder(at(1, 20, 59))
        verifyReminders(0)

        plugin.updateOvernightExpirationReminder(at(1, 21))
        plugin.updateOvernightExpirationReminder(at(2, 0, 30))
        verifyReminders(1)
    }

    @Test
    fun overnightReminderCoversPodAlreadyInGracePeriod() {
        runningPod(expiry = at(1, 18))

        plugin.updateOvernightExpirationReminder(at(1, 21))
        verifyReminders(1)
    }

    @Test
    fun overnightReminderSkipsPodExpiringAfterWakeUp() {
        runningPod(expiry = at(2, 8))

        plugin.updateOvernightExpirationReminder(at(1, 21))
        plugin.updateOvernightExpirationReminder(at(2, 7, 59))
        verifyReminders(0)
    }

    @Test
    fun overnightReminderSupportsReminderHourAfterMidnight() {
        runningPod(expiry = at(2, 5), reminderHour = 1)

        plugin.updateOvernightExpirationReminder(at(1, 23))
        verifyReminders(0)
        plugin.updateOvernightExpirationReminder(at(2, 1))
        verifyReminders(1)
    }

    @Test
    fun overnightReminderIsDismissedWhenDisabledOrPodReplaced() {
        runningPod(expiry = at(2, 3))
        plugin.updateOvernightExpirationReminder(at(1, 21))

        runningPod(expiry = at(4, 21, 30), activationTime = 2L)
        plugin.updateOvernightExpirationReminder(at(1, 21, 30))
        assertEquals(1, dismissals())
        verifyReminders(1)

        plugin.updateOvernightExpirationReminder(at(4, 21))
        verifyReminders(2)
        runningPod(expiry = at(4, 21, 30), activationTime = 2L, enabled = false)
        plugin.updateOvernightExpirationReminder(at(4, 21, 1))
        assertEquals(2, dismissals())
        verifyReminders(2)
    }
}
