package app.aaps.plugins.automation.triggers

import app.aaps.core.interfaces.rx.weardata.EventData.ActionSleepState.SleepState
import app.aaps.plugins.automation.services.SleepStateContainer
import com.google.common.truth.Truth.assertThat
import org.json.JSONObject
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.Mockito.`when`
import org.skyscreamer.jsonassert.JSONAssert

class TriggerSleepStateTest : TriggerTestBase() {

    private val minute = 60_000L

    private fun trigger(state: SleepState = SleepState.ASLEEP, minutes: Int = 15) =
        TriggerSleepState(injector).setValue(state, minutes)

    private fun reported(state: SleepState, since: Long, lastUpdate: Long = now) {
        `when`(sleepStateContainer.state).thenReturn(SleepStateContainer.State(state, since, lastUpdate))
    }

    @Test
    fun shouldRunWithoutData() {
        `when`(sleepStateContainer.state).thenReturn(null)
        assertThat(trigger().shouldRun()).isFalse()
    }

    @Test
    fun shouldRunWhenStateHeldLongEnough() {
        reported(SleepState.ASLEEP, since = now - 20 * minute)
        assertThat(trigger(SleepState.ASLEEP, 15).shouldRun()).isTrue()
        assertThat(trigger(SleepState.AWAKE, 15).shouldRun()).isFalse()
    }

    @Test
    fun shouldNotRunWhenStateTooRecent() {
        reported(SleepState.AWAKE, since = now - 10 * minute)
        assertThat(trigger(SleepState.AWAKE, 15).shouldRun()).isFalse()
    }

    @Test
    fun shouldNotRunWhenDataStale() {
        reported(SleepState.ASLEEP, since = now - 300 * minute, lastUpdate = now - TriggerSleepState.STALE_AFTER_MILLIS - 1)
        assertThat(trigger(SleepState.ASLEEP, 15).shouldRun()).isFalse()
    }

    @Test
    fun manualModeChangeDuringPeriodWins() {
        val since = now - 4 * 60 * minute
        reported(SleepState.AWAKE, since = since)
        // e.g. user switched to Closed Loop at bedtime while the watch still says awake
        `when`(apsModeChangeTracker.lastManualChange(anyLong())).thenReturn(now - 2 * minute)
        assertThat(trigger(SleepState.AWAKE, 5).shouldRun()).isFalse()
    }

    @Test
    fun pendingManualModeChangeBlocks() {
        reported(SleepState.ASLEEP, since = now - 60 * minute)
        `when`(apsModeChangeTracker.isManualChangePending(anyLong())).thenReturn(true)
        assertThat(trigger(SleepState.ASLEEP, 15).shouldRun()).isFalse()
    }

    @Test
    fun manualModeChangeBeforePeriodDoesNotBlock() {
        val since = now - 60 * minute
        reported(SleepState.ASLEEP, since = since)
        `when`(apsModeChangeTracker.lastManualChange(anyLong())).thenReturn(since - 1)
        assertThat(trigger(SleepState.ASLEEP, 15).shouldRun()).isTrue()
    }

    @Test
    fun jsonRoundTrip() {
        val json = """{"data":{"state":"AWAKE","minutes":30},"type":"TriggerSleepState"}"""
        JSONAssert.assertEquals(json, trigger(SleepState.AWAKE, 30).toJSON(), true)
        val t = TriggerDummy(injector).instantiate(JSONObject(json)) as TriggerSleepState
        assertThat(t.sleepState.value).isEqualTo(SleepState.AWAKE)
        assertThat(t.minDuration.getMinutes()).isEqualTo(30)
    }
}
