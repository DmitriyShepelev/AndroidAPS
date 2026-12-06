package app.aaps.pump.omnipod.dash.driver.pod.state

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.sharedPreferences.SP
import app.aaps.pump.omnipod.dash.R
import app.aaps.pump.omnipod.dash.driver.pod.definition.PodStatus
import app.aaps.pump.omnipod.dash.driver.pod.response.DefaultStatusResponse
import app.aaps.pump.omnipod.dash.ui.DashZeroReservoirNotification
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import kotlin.test.assertNotNull

class OmnipodDashZeroReservoirTest {

    private var storedState: String? = null
    private val preferences = mock<SP> {
        on { contains(R.string.key_omnipod_dash_pod_state) } doAnswer { storedState != null }
        on { getString(R.string.key_omnipod_dash_pod_state, "") } doAnswer { storedState.orEmpty() }
    }.also {
        doAnswer { invocation -> storedState = invocation.getArgument<String>(1) }
            .whenever(it).putString(eq(R.string.key_omnipod_dash_pod_state), any())
    }
    private val notification = mock<DashZeroReservoirNotification>()
    private val logger = mock<AAPSLogger> {
        on { error(eq(LTag.PUMPCOMM), any(), any<Throwable>()) } doAnswer { throw it.getArgument<Throwable>(2) }
    }
    private fun newManager() = OmnipodDashPodStateManagerImpl(logger, preferences, mock<RxBus>(), notification)

    @Test
    fun onlyAnActivePodReportingExactZeroAlerts() {
        val manager = newManager()
        manager.updateFromDefaultStatusResponse(status(PodStatus.RUNNING_BELOW_MIN_VOLUME, 1))
        manager.updateFromDefaultStatusResponse(status(PodStatus.RUNNING_ABOVE_MIN_VOLUME, 1023))
        manager.updateFromDefaultStatusResponse(status(PodStatus.UID_SET, 0))
        manager.updateFromDefaultStatusResponse(status(PodStatus.DEACTIVATED, 0))
        verifyNoInteractions(notification)

        manager.updateFromDefaultStatusResponse(status(PodStatus.RUNNING_BELOW_MIN_VOLUME, 0))
        verify(notification).show()
    }

    @Test
    fun alertsOncePerPodAcrossRestartAndRearmsAfterReset() {
        whenever(notification.show()).thenReturn(true)
        val zero = status(PodStatus.RUNNING_BELOW_MIN_VOLUME, 0)
        val manager = newManager()
        manager.updateFromDefaultStatusResponse(zero)
        manager.updateFromDefaultStatusResponse(zero)

        assertNotNull(storedState)
        val restarted = newManager()
        restarted.updateFromDefaultStatusResponse(zero)
        verify(notification).show()

        restarted.reset()
        verify(notification).dismiss()
        restarted.updateFromDefaultStatusResponse(zero)
        verify(notification, times(2)).show()
    }

    @Test
    fun retriesWhenAndroidCouldNotPostTheAlert() {
        whenever(notification.show()).thenReturn(false, true)
        val zero = status(PodStatus.RUNNING_BELOW_MIN_VOLUME, 0)
        val manager = newManager()
        repeat(3) { manager.updateFromDefaultStatusResponse(zero) }

        verify(notification, times(2)).show()
    }

    private fun status(podStatus: PodStatus, reservoirPulses: Int) = DefaultStatusResponse(
        ByteArray(10).apply {
            this[1] = podStatus.value
            this[8] = (reservoirPulses shr 8).toByte()
            this[9] = reservoirPulses.toByte()
        }
    )
}
