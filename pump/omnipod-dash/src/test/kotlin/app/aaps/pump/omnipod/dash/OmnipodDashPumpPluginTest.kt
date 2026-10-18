package app.aaps.pump.omnipod.dash

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.notifications.Notification
import app.aaps.core.interfaces.objects.Instantiator
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.pump.DetailedBolusInfo
import app.aaps.core.interfaces.pump.PumpEnactResult
import app.aaps.core.interfaces.pump.PumpSync
import app.aaps.core.interfaces.queue.CommandQueue
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.AapsSchedulers
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.sharedPreferences.SP
import app.aaps.core.interfaces.ui.UiInteraction
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.interfaces.utils.DecimalFormatter
import app.aaps.core.interfaces.utils.fabric.FabricPrivacy
import app.aaps.pump.omnipod.common.definition.OmnipodCommandType
import app.aaps.pump.omnipod.common.queue.command.CommandPlayTestBeep
import app.aaps.pump.omnipod.dash.driver.OmnipodDashManager
import app.aaps.pump.omnipod.dash.driver.pod.definition.ActivationProgress
import app.aaps.pump.omnipod.dash.driver.pod.definition.BeepType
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
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Answers
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.Mockito
import org.mockito.Mockito.`when`
import org.mockito.Mockito.verify
import kotlin.test.assertSame

class OmnipodDashPumpPluginTest {

    private val manager = Mockito.mock(OmnipodDashManager::class.java)
    private val activeCommand = OmnipodDashPodStateManager.ActiveCommand(1, 1, 0, 1L, null, null, null, null)
    private var confirmation: Maybe<CommandConfirmed> = Maybe.empty()
    private var tempBasalActive = false
    private val podState = Mockito.mock(OmnipodDashPodStateManager::class.java) { invocation ->
        when (invocation.method.name) {
            "getActiveCommand"       -> activeCommand
            "getTempBasalActive"      -> tempBasalActive
            "observeNoActiveCommand" -> Completable.complete()
            "createActiveCommand"    -> Single.just(activeCommand)
            "updateActiveCommand"    -> confirmation
            else                     -> Answers.RETURNS_DEFAULTS.answer(invocation)
        }
    }
    private val history = Mockito.mock(DashHistory::class.java) { invocation ->
        when (invocation.method.name) {
            "createRecord"    -> Single.just(1L)
            "updateFromState" -> Completable.complete()
            "getById"         -> HistoryRecord(1L, 0L, 0L, OmnipodCommandType.PLAY_TEST_BEEP, InitialResult.SENT, null, null, ResolvedResult.SUCCESS, null)
            else              -> Answers.RETURNS_DEFAULTS.answer(invocation)
        }
    }
    private val pumpSync = Mockito.mock(PumpSync::class.java)
    private val instantiator = Mockito.mock(Instantiator::class.java)
    private val rh = Mockito.mock(ResourceHelper::class.java)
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
            manager, podState, Mockito.mock(SP::class.java), Mockito.mock(ProfileFunction::class.java),
            history, pumpSync, Mockito.mock(RxBus::class.java), Mockito.mock(AapsSchedulers::class.java),
            Mockito.mock(FabricPrivacy::class.java), Mockito.mock(DateUtil::class.java), uiInteraction,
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
    fun canceledBolusWithCommandErrorDoesNotReportSuccess() {
        val result = Mockito.mock(PumpEnactResult::class.java, Answers.RETURNS_SELF)
        `when`(instantiator.providePumpEnactResult()).thenReturn(result)
        `when`(podState.activationProgress).thenReturn(ActivationProgress.COMPLETED)
        `when`(manager.bolus(1.0, false, false)).thenReturn(Observable.empty())
        plugin.bolusCanceled = true

        assertSame(result, plugin.deliverTreatment(DetailedBolusInfo().apply { insulin = 1.0 }))
        verify(result).success(false)
    }
}
