package app.aaps.plugins.automation.services

import app.aaps.core.interfaces.rx.events.EventApsModeChange
import app.aaps.core.interfaces.rx.events.EventApsModeChange.Status
import app.aaps.core.keys.Preferences
import app.aaps.plugins.automation.actions.ActionSetApsMode
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock

class ApsModeChangeTrackerTest {

    private val sut = ApsModeChangeTracker(mock(Preferences::class.java))
    private val manual = "ApsModeChange:OPEN"
    private val automation = ActionSetApsMode.INITIATOR_PREFIX + "CLOSED"

    @Test
    fun manualChangeIsPendingUntilConfirmed() {
        sut.onApsModeChange(EventApsModeChange("OPEN", manual, Status.REQUESTED), 1000L)
        assertThat(sut.isManualChangePending(2500L)).isTrue()
        sut.onApsModeChange(EventApsModeChange("OPEN", manual, Status.CONFIRMED), 2000L)
        assertThat(sut.isManualChangePending(2500L)).isFalse()
        assertThat(sut.lastManualChange(2500L)).isEqualTo(2000L)
    }

    @Test
    fun failedManualChangeIsNotRecorded() {
        sut.onApsModeChange(EventApsModeChange("OPEN", manual, Status.REQUESTED), 1000L)
        sut.onApsModeChange(EventApsModeChange("OPEN", manual, Status.FAILED), 2000L)
        assertThat(sut.isManualChangePending(2500L)).isFalse()
        assertThat(sut.lastManualChange(2500L)).isEqualTo(0L)
    }

    @Test
    fun droppedManualChangeTimesOutAsConfirmed() {
        sut.onApsModeChange(EventApsModeChange("OPEN", manual, Status.REQUESTED), 1000L)
        assertThat(sut.isManualChangePending(1000L + ApsModeChangeTracker.PENDING_TIMEOUT_MILLIS)).isTrue()
        val later = 1000L + ApsModeChangeTracker.PENDING_TIMEOUT_MILLIS + 1
        assertThat(sut.isManualChangePending(later)).isFalse()
        assertThat(sut.lastManualChange(later)).isEqualTo(1000L)
    }

    @Test
    fun lateFailureAfterTimeoutRestoresPreviousManualChange() {
        sut.onApsModeChange(EventApsModeChange("OPEN", manual, Status.REQUESTED), 100L)
        sut.onApsModeChange(EventApsModeChange("OPEN", manual, Status.CONFIRMED), 500L)
        sut.onApsModeChange(EventApsModeChange("CLOSED", manual, Status.REQUESTED), 1000L)
        val later = 1000L + ApsModeChangeTracker.PENDING_TIMEOUT_MILLIS + 1
        assertThat(sut.lastManualChange(later)).isEqualTo(1000L)
        sut.onApsModeChange(EventApsModeChange("CLOSED", manual, Status.FAILED), later + 1)
        assertThat(sut.lastManualChange(later + 2)).isEqualTo(500L)
    }

    @Test
    fun automationChangeIsNotManual() {
        sut.onApsModeChange(EventApsModeChange("CLOSED", automation, Status.REQUESTED), 1000L)
        assertThat(sut.isManualChangePending(2500L)).isFalse()
        sut.onApsModeChange(EventApsModeChange("CLOSED", automation, Status.CONFIRMED), 2000L)
        assertThat(sut.lastManualChange(2500L)).isEqualTo(0L)
    }
}
