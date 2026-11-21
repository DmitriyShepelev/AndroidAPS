package app.aaps.wear.sleep

import android.content.Context
import androidx.health.services.client.data.UserActivityState
import app.aaps.core.interfaces.rx.weardata.EventData.ActionSleepState
import app.aaps.core.interfaces.rx.weardata.EventData.ActionSleepState.SleepState
import app.aaps.shared.tests.AAPSLoggerTest
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock

internal class SleepStateListenerTest {

    private class FakeAlarm : KeepAliveAlarm(mock(Context::class.java)) {

        var scheduled = 0
        var cancelled = false
        override fun schedule(delayMillis: Long) {
            scheduled++
        }

        override fun cancel() {
            cancelled = true
        }
    }

    private val sent = mutableListOf<ActionSleepState>()
    private val alarm = FakeAlarm()
    private lateinit var listener: SleepStateListener

    @BeforeEach
    fun setup() {
        listener = SleepStateListener(mock(Context::class.java), AAPSLoggerTest(), alarm)
        listener.sendSleepState = { sent.add(it) }
    }

    @Test
    fun sendsOnlyStateChanges() {
        listener.onUserActivityState(UserActivityState.USER_ACTIVITY_ASLEEP, 1000L, 1500L)
        listener.onUserActivityState(UserActivityState.USER_ACTIVITY_ASLEEP, 2000L, 2500L)
        listener.onUserActivityState(UserActivityState.USER_ACTIVITY_UNKNOWN, 3000L, 3500L)
        listener.onUserActivityState(UserActivityState.USER_ACTIVITY_PASSIVE, 4000L, 4500L)
        listener.onUserActivityState(UserActivityState.USER_ACTIVITY_EXERCISE, 5000L, 5500L)

        assertThat(sent.map { Triple(it.state, it.stateChangeTime, it.timestamp) }).containsExactly(
            Triple(SleepState.ASLEEP, 1000L, 1500L),
            Triple(SleepState.AWAKE, 4000L, 4500L),
        ).inOrder()
    }

    @Test
    fun resendKeepsOriginalChangeTimeAndRearmsAlarm() {
        assertThat(alarm.scheduled).isEqualTo(1)
        listener.resend(100L)
        assertThat(sent).isEmpty()
        assertThat(alarm.scheduled).isEqualTo(2)

        listener.onUserActivityState(UserActivityState.USER_ACTIVITY_ASLEEP, 1000L, 1500L)
        listener.resend(9000L)
        assertThat(sent.last().state).isEqualTo(SleepState.ASLEEP)
        assertThat(sent.last().stateChangeTime).isEqualTo(1000L)
        assertThat(sent.last().timestamp).isEqualTo(9000L)
    }

    @Test
    fun unknownStateStopsKeepAlive() {
        listener.onUserActivityState(UserActivityState.USER_ACTIVITY_ASLEEP, 1000L, 1500L)
        listener.onUserActivityState(UserActivityState.USER_ACTIVITY_UNKNOWN, 2000L, 2500L)
        sent.clear()
        listener.resend(9000L)
        assertThat(sent).isEmpty()
    }

    @Test
    fun disposeCancelsAlarm() {
        listener.dispose()
        assertThat(alarm.cancelled).isTrue()
        val before = alarm.scheduled
        listener.resend(9000L)
        assertThat(alarm.scheduled).isEqualTo(before)
    }
}
