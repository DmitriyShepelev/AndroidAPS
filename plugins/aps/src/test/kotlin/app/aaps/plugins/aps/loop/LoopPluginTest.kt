package app.aaps.plugins.aps.loop

import android.app.NotificationManager
import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import androidx.preference.PreferenceManager
import app.aaps.core.data.aps.ApsMode
import app.aaps.core.data.model.TB
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.data.pump.defs.PumpDescription
import app.aaps.core.data.time.T
import app.aaps.core.interfaces.constraints.ConstraintsChecker
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.logging.UserEntryLogger
import app.aaps.core.interfaces.nsclient.ProcessedDeviceStatusData
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.interfaces.pump.PumpEnactResult
import app.aaps.core.interfaces.queue.Callback
import app.aaps.core.interfaces.queue.CommandQueue
import app.aaps.core.interfaces.receivers.ReceiverStatusStore
import app.aaps.core.interfaces.rx.events.EventApsModeChange
import app.aaps.core.interfaces.ui.UiInteraction
import app.aaps.core.keys.StringKey
import app.aaps.core.nssdk.interfaces.RunningConfiguration
import app.aaps.core.validators.preferences.AdaptiveIntPreference
import app.aaps.core.validators.preferences.AdaptiveListPreference
import app.aaps.pump.virtual.VirtualPumpPlugin
import app.aaps.shared.tests.TestBaseWithProfile
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyBoolean
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.eq
import org.mockito.ArgumentCaptor
import org.mockito.Mock
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify

class LoopPluginTest : TestBaseWithProfile() {

    @Mock lateinit var constraintChecker: ConstraintsChecker
    @Mock lateinit var commandQueue: CommandQueue
    @Mock lateinit var virtualPumpPlugin: VirtualPumpPlugin
    @Mock lateinit var receiverStatusStore: ReceiverStatusStore
    @Mock lateinit var notificationManager: NotificationManager
    @Mock lateinit var persistenceLayer: PersistenceLayer
    @Mock lateinit var uel: UserEntryLogger
    @Mock lateinit var runningConfiguration: RunningConfiguration
    @Mock lateinit var uiInteraction: UiInteraction
    @Mock lateinit var sharedPrefs: SharedPreferences
    @Mock lateinit var processedDeviceStatusData: ProcessedDeviceStatusData

    private lateinit var loopPlugin: LoopPlugin

    init {
        addInjector {
            if (it is AdaptiveIntPreference) {
                it.profileUtil = profileUtil
                it.preferences = preferences
                it.sharedPrefs = sharedPrefs
                it.config = config
            }
            if (it is AdaptiveListPreference) {
                it.preferences = preferences
            }
        }
    }

    @BeforeEach fun prepare() {
        preferenceManager = PreferenceManager(context)
        loopPlugin = LoopPlugin(
            aapsLogger, aapsSchedulers, rxBus, sp, preferences, config,
            constraintChecker, rh, profileFunction, context, commandQueue, activePlugin, virtualPumpPlugin, iobCobCalculator, processedTbrEbData, receiverStatusStore, fabricPrivacy, dateUtil, uel,
            persistenceLayer, runningConfiguration, uiInteraction, instantiator, processedDeviceStatusData
        )
        `when`(activePlugin.activePump).thenReturn(virtualPumpPlugin)
        `when`(context.getSystemService(Context.NOTIFICATION_SERVICE)).thenReturn(notificationManager)
    }

    @Test
    fun testPluginInterface() {
        `when`(rh.gs(app.aaps.core.ui.R.string.loop)).thenReturn("Loop")
        `when`(rh.gs(app.aaps.plugins.aps.R.string.loop_shortname)).thenReturn("LOOP")
        `when`(preferences.get(StringKey.LoopApsMode)).thenReturn(ApsMode.CLOSED.name)
        val pumpDescription = PumpDescription()
        `when`(virtualPumpPlugin.pumpDescription).thenReturn(pumpDescription)
        assertThat(loopPlugin.pluginDescription.fragmentClass).isEqualTo(LoopFragment::class.java.name)
        assertThat(loopPlugin.getType()).isEqualTo(PluginType.LOOP)
        assertThat(loopPlugin.name).isEqualTo("Loop")
        assertThat(loopPlugin.nameShort).isEqualTo("LOOP")
        assertThat(loopPlugin.hasFragment()).isTrue()
        assertThat(loopPlugin.showInList(PluginType.LOOP)).isTrue()
        assertThat(loopPlugin.preferencesId.toLong()).isEqualTo(PluginDescription.PREFERENCE_SCREEN)

        // Plugin is disabled by default
        assertThat(loopPlugin.isEnabled()).isFalse()
        loopPlugin.setPluginEnabled(PluginType.LOOP, true)
        assertThat(loopPlugin.isEnabled()).isTrue()

        // No temp basal capable pump should disable plugin
        virtualPumpPlugin.pumpDescription.isTempBasalCapable = false
        assertThat(loopPlugin.isEnabled()).isFalse()
        virtualPumpPlugin.pumpDescription.isTempBasalCapable = true

        // Fragment is hidden by default
        assertThat(loopPlugin.isFragmentVisible()).isFalse()
        loopPlugin.setFragmentVisible(PluginType.LOOP, true)
        assertThat(loopPlugin.isFragmentVisible()).isTrue()
    }

    @Test
    fun handleApsModeChangeWithActiveTbrCancelsAndInvokes() {
        val pumpDescription = PumpDescription()
        `when`(virtualPumpPlugin.pumpDescription).thenReturn(pumpDescription)
        val activeTbr = TB(
            timestamp = 0L,
            duration = T.mins(30).msecs(),
            rate = 0.0,
            isAbsolute = true,
            type = TB.Type.NORMAL
        )
        `when`(processedTbrEbData.getTempBasalIncludingConvertedExtended(anyLong())).thenReturn(activeTbr)

        loopPlugin.handleApsModeChange("test-with-tbr")

        verify(commandQueue).cancelTempBasal(eq(true), any())
    }

    @Test
    fun handleApsModeChangeWithoutActiveTbrSkipsCancel() {
        val pumpDescription = PumpDescription()
        `when`(virtualPumpPlugin.pumpDescription).thenReturn(pumpDescription)
        `when`(processedTbrEbData.getTempBasalIncludingConvertedExtended(anyLong())).thenReturn(null)

        val events = mutableListOf<EventApsModeChange>()
        rxBus.toObservable(EventApsModeChange::class.java).subscribe { events.add(it) }

        loopPlugin.handleApsModeChange("test-without-tbr")

        verify(commandQueue, never()).cancelTempBasal(anyBoolean(), any())
        assertThat(events.map { it.initiator to it.status }).containsExactly(
            "test-without-tbr" to EventApsModeChange.Status.REQUESTED,
            "test-without-tbr" to EventApsModeChange.Status.CONFIRMED
        ).inOrder()
    }

    @Test
    fun failedModeChangeCancellationDoesNotInvokeLoop() {
        val activeTbr = TB(
            timestamp = 0L,
            duration = T.mins(30).msecs(),
            rate = 0.0,
            isAbsolute = true,
            type = TB.Type.NORMAL
        )
        `when`(processedTbrEbData.getTempBasalIncludingConvertedExtended(anyLong())).thenReturn(activeTbr)
        `when`(preferences.get(StringKey.LoopApsMode)).thenReturn(ApsMode.OPEN.name)
        LoopPlugin::class.java.getDeclaredField("lastConfirmedApsMode").apply { isAccessible = true }.set(loopPlugin, ApsMode.CLOSED.name)
        val handler = mock(Handler::class.java)
        LoopPlugin::class.java.getDeclaredField("handler").apply { isAccessible = true }.set(loopPlugin, handler)

        val events = mutableListOf<EventApsModeChange>()
        rxBus.toObservable(EventApsModeChange::class.java).subscribe { events.add(it) }

        loopPlugin.handleApsModeChange("mode-change")
        val callback = ArgumentCaptor.forClass(Callback::class.java)
        verify(commandQueue).cancelTempBasal(eq(true), callback.capture())
        val result = mock(PumpEnactResult::class.java)
        `when`(result.success).thenReturn(false)
        `when`(result.comment).thenReturn("Cancellation failed")
        `when`(rh.gs(app.aaps.core.ui.R.string.temp_basal_delivery_error)).thenReturn("Basal error")
        callback.value.result(result).run()

        verify(handler, never()).post(any())
        verify(preferences).put(StringKey.LoopApsMode, ApsMode.CLOSED.name)
        verify(uiInteraction).runAlarm(anyString(), anyString(), anyInt())
        assertThat(events.map { it.status }).containsExactly(EventApsModeChange.Status.REQUESTED, EventApsModeChange.Status.FAILED).inOrder()
    }

    @Test
    fun supersededModeChangeCannotRevertNewerChoice() {
        val activeTbr = TB(
            timestamp = 0L,
            duration = T.mins(30).msecs(),
            rate = 0.0,
            isAbsolute = true,
            type = TB.Type.NORMAL
        )
        `when`(processedTbrEbData.getTempBasalIncludingConvertedExtended(anyLong())).thenReturn(activeTbr)
        `when`(preferences.get(StringKey.LoopApsMode)).thenReturn(ApsMode.OPEN.name, ApsMode.LGS.name)
        LoopPlugin::class.java.getDeclaredField("lastConfirmedApsMode").apply { isAccessible = true }.set(loopPlugin, ApsMode.CLOSED.name)
        val handler = mock(Handler::class.java)
        LoopPlugin::class.java.getDeclaredField("handler").apply { isAccessible = true }.set(loopPlugin, handler)

        loopPlugin.handleApsModeChange("open")
        loopPlugin.handleApsModeChange("lgs")
        val callbacks = ArgumentCaptor.forClass(Callback::class.java)
        verify(commandQueue, org.mockito.Mockito.times(2)).cancelTempBasal(eq(true), callbacks.capture())
        val failed = mock(PumpEnactResult::class.java)
        `when`(failed.success).thenReturn(false)
        callbacks.allValues[0].result(failed).run()
        val succeeded = mock(PumpEnactResult::class.java)
        `when`(succeeded.success).thenReturn(true)
        callbacks.allValues[1].result(succeeded).run()

        verify(preferences, never()).put(StringKey.LoopApsMode, ApsMode.CLOSED.name)
        verify(handler).post(any())
    }


    /* ***********  not working
    @Test
    public void eventTreatmentChangeShouldTriggerInvoke() {

        // Unregister tested plugin to prevent calling real invoke
        MainApp.bus().unregister(loopPlugin);

        class MockedLoopPlugin extends LoopPlugin {
            boolean invokeCalled = false;

            @Override
            public void invoke(String initiator, boolean allowNotification) {
                invokeCalled = true;
            }

        }

        MockedLoopPlugin mockedLoopPlugin = new MockedLoopPlugin();
        Treatment t = new Treatment();
        bus.post(new EventTreatmentChange(t));
        assertThat(mockedLoopPlugin.invokeCalled).isTrue();
    }
*/
}
