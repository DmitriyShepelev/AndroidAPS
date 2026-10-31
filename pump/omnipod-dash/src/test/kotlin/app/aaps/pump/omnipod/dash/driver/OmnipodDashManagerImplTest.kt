package app.aaps.pump.omnipod.dash.driver

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.rx.AapsSchedulers
import app.aaps.pump.omnipod.dash.driver.comm.OmnipodDashBleManager
import app.aaps.pump.omnipod.dash.driver.comm.exceptions.MessageIOException
import app.aaps.pump.omnipod.dash.driver.event.PodEvent
import app.aaps.pump.omnipod.dash.driver.pod.command.GetVersionCommand
import app.aaps.pump.omnipod.dash.driver.pod.definition.ActivationProgress
import app.aaps.pump.omnipod.dash.driver.pod.response.VersionResponse
import app.aaps.pump.omnipod.dash.driver.pod.state.OmnipodDashPodStateManager
import io.reactivex.rxjava3.core.Observable
import io.reactivex.rxjava3.schedulers.Schedulers
import org.junit.jupiter.api.Test
import org.mockito.Answers
import org.mockito.Mockito
import org.mockito.Mockito.`when`
import org.mockito.Mockito.verify
import org.mockito.kotlin.any
import org.mockito.kotlin.eq

class OmnipodDashManagerImplTest {

    @Test
    fun missingCachedVersionFieldsAreRefetchedBeforeSettingUniqueId() {
        val podState = Mockito.mock(OmnipodDashPodStateManager::class.java)
        `when`(podState.activationProgress).thenReturn(ActivationProgress.GOT_POD_VERSION)
        `when`(podState.lotNumber).thenReturn(null)
        `when`(podState.podSequenceNumber).thenReturn(null)
        val error = MessageIOException("Pod alarm: ALARM_PUMP_EXPIRED")
        val bleManager = Mockito.mock(OmnipodDashBleManager::class.java) { invocation ->
            when (invocation.method.name) {
                "pairNewPod"  -> Observable.just(PodEvent.AlreadyPaired)
                "connect"     -> Observable.empty<PodEvent>()
                "sendCommand" -> Observable.error<PodEvent>(error)
                else          -> Answers.RETURNS_DEFAULTS.answer(invocation)
            }
        }
        val schedulers = Mockito.mock(AapsSchedulers::class.java)
        `when`(schedulers.io).thenReturn(Schedulers.trampoline())

        val manager = OmnipodDashManagerImpl(Mockito.mock(AAPSLogger::class.java), podState, bleManager, schedulers)

        manager.activatePodPart1(null).test().assertError(error)
        verify(bleManager).sendCommand(any<GetVersionCommand>(), eq(VersionResponse::class))
    }
}
