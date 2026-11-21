package app.aaps.plugins.automation.services

import app.aaps.core.interfaces.rx.weardata.EventData.ActionSleepState
import app.aaps.core.interfaces.rx.weardata.EventData.ActionSleepState.SleepState
import app.aaps.core.keys.Preferences
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock

class SleepStateContainerTest {

    private val minute = 60_000L

    @Test
    fun durationIsTakenFromWatchNotItsClock() {
        val sut = SleepStateContainer(mock(Preferences::class.java))
        val phoneNow = 1_000_000_000L
        val watchNow = phoneNow - 20 * minute // watch clock 20 min slow
        // State just changed on the watch
        sut.update(ActionSleepState(watchNow, watchNow, SleepState.ASLEEP, "watch"), phoneNow)
        assertThat(sut.state).isEqualTo(SleepStateContainer.State(SleepState.ASLEEP, phoneNow, phoneNow))
        // Keep-alive 15 min later
        sut.update(ActionSleepState(watchNow + 15 * minute, watchNow, SleepState.ASLEEP, "watch"), phoneNow + 15 * minute)
        assertThat(sut.state!!.since).isEqualTo(phoneNow)
    }
}
