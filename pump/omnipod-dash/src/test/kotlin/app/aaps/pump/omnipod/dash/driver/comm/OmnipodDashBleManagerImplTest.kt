package app.aaps.pump.omnipod.dash.driver.comm

import android.content.Context
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.sharedPreferences.SP
import app.aaps.pump.omnipod.dash.driver.comm.exceptions.MessageIOException
import app.aaps.pump.omnipod.dash.driver.comm.session.CommandReceiveSuccess
import app.aaps.pump.omnipod.dash.driver.comm.session.CommandSendSuccess
import app.aaps.pump.omnipod.dash.driver.comm.session.Connection
import app.aaps.pump.omnipod.dash.driver.comm.session.Session
import app.aaps.pump.omnipod.dash.driver.event.PodEvent
import app.aaps.pump.omnipod.dash.driver.pod.command.GetVersionCommand
import app.aaps.pump.omnipod.dash.driver.pod.response.AlarmStatusResponse
import app.aaps.pump.omnipod.dash.driver.pod.response.VersionResponse
import app.aaps.pump.omnipod.dash.driver.pod.state.OmnipodDashPodStateManager
import org.apache.commons.codec.binary.Hex
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import org.mockito.Mockito.`when`

class OmnipodDashBleManagerImplTest {

    private val session = Mockito.mock(Session::class.java)
    private val connection = Mockito.mock(Connection::class.java)
    private val command = GetVersionCommand.Builder()
        .setSequenceNumber(0)
        .setUniqueId(GetVersionCommand.DEFAULT_UNIQUE_ID)
        .build()
    private lateinit var manager: OmnipodDashBleManagerImpl

    @BeforeEach
    fun setUp() {
        manager = OmnipodDashBleManagerImpl(
            Mockito.mock(Context::class.java),
            Mockito.mock(AAPSLogger::class.java),
            Mockito.mock(OmnipodDashPodStateManager::class.java),
            Mockito.mock(Config::class.java),
            Mockito.mock(SP::class.java)
        )
        `when`(connection.session).thenReturn(session)
        OmnipodDashBleManagerImpl::class.java.getDeclaredField("connection").apply { isAccessible = true }.set(manager, connection)
        `when`(session.sendCommand(command)).thenReturn(CommandSendSuccess)
    }

    @Test
    fun expiredPodAlarmCannotCompleteVersionCommand() {
        val encoded = Hex.decodeHex("021602080100000501BD00000003FF01950000000000670A")
        encoded[3] = 0x0f
        encoded[10] = 0x1c
        val alarm = AlarmStatusResponse(encoded)
        `when`(session.readAndAckResponse()).thenReturn(CommandReceiveSuccess(alarm))

        manager.sendCommand(command, VersionResponse::class).test()
            .assertValueCount(3)
            .assertValueAt(2) { it is PodEvent.ResponseReceived && it.response === alarm }
            .assertError { it is MessageIOException && it.message?.contains("ALARM_PUMP_EXPIRED") == true }
            .assertNotComplete()
    }

    @Test
    fun expectedVersionResponseStillCompletes() {
        val version = VersionResponse(Hex.decodeHex("0115040A00010300040208146CC1000954D400FFFFFFFF"))
        `when`(session.readAndAckResponse()).thenReturn(CommandReceiveSuccess(version))

        manager.sendCommand(command, VersionResponse::class).test()
            .assertValueCount(3)
            .assertValueAt(2) { it is PodEvent.ResponseReceived && it.response === version }
            .assertComplete()
            .assertNoErrors()
    }
}
