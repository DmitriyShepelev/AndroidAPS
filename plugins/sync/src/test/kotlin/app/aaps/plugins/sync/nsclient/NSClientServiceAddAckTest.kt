package app.aaps.plugins.sync.nsclient

import androidx.work.Data
import app.aaps.core.utils.receivers.DataWorkerStorage
import app.aaps.plugins.sync.nsclient.services.NSClientService
import app.aaps.shared.tests.TestBaseWithProfile
import com.google.common.truth.Truth.assertThat
import io.socket.client.Ack
import io.socket.client.Socket
import io.socket.emitter.Emitter
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.Mockito.`when`
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.verify
import org.mockito.Mockito.never
import org.mockito.ArgumentMatchers.eq
import org.mockito.kotlin.any
import org.mockito.kotlin.isNull

class NSClientServiceAddAckTest : TestBaseWithProfile() {

    @Mock lateinit var socket: Socket
    @Mock lateinit var dataWorkerStorage: DataWorkerStorage

    private lateinit var service: NSClientService
    private val callbacks = mutableListOf<Ack>()
    private val record = Any()

    @BeforeEach
    fun prepare() {
        service = NSClientService().also {
            it.aapsLogger = aapsLogger
            it.rxBus = rxBus
            it.dateUtil = dateUtil
            it.dataWorkerStorage = dataWorkerStorage
            it.isConnected = true
            it.hasWriteAuth = true
            NSClientService::class.java.getDeclaredField("socket").apply {
                isAccessible = true
                set(it, socket)
            }
        }
        `when`(socket.connected()).thenReturn(true)
        `when`(dataWorkerStorage.storeInputData(any(), isNull())).thenReturn(Data.EMPTY)
        doAnswer { invocation ->
            callbacks.add(invocation.arguments[2] as Ack)
            socket
        }.`when`(socket).emit(eq("dbAdd"), any<JSONObject>(), any<Ack>())
    }

    @Test
    fun returnsTrueOnlyAfterValidServerAck() = runTest {
        val upload = async { service.dbAddAwaitAck("devicestatus", JSONObject(), record, "") }
        runCurrent()
        assertThat(upload.isCompleted).isFalse()

        callbacks.single().call(JSONArray().put(JSONObject().put("_id", "server-id")))
        runCurrent()

        assertThat(upload.await()).isTrue()
        verify(dataWorkerStorage).enqueue(any())
    }

    @Test
    fun rejectsMissingIdAndServerError() = runTest {
        val missingId = async { service.dbAddAwaitAck("devicestatus", JSONObject(), record, "") }
        runCurrent()
        callbacks.last().call(JSONArray().put(JSONObject()))
        assertThat(missingId.await()).isFalse()

        val rejected = async { service.dbAddAwaitAck("devicestatus", JSONObject(), record, "") }
        runCurrent()
        callbacks.last().call(JSONObject().put("result", "Invalid data"))
        assertThat(rejected.await()).isFalse()
        verify(dataWorkerStorage, never()).enqueue(any())
    }

    @Test
    fun timesOutWithoutServerAck() = runTest {
        val upload = async { service.dbAddAwaitAck("devicestatus", JSONObject(), record, "") }
        runCurrent()
        advanceTimeBy(60_001)
        runCurrent()

        assertThat(upload.await()).isFalse()
    }

    @Test
    fun disconnectFailsPendingUpload() = runTest {
        val upload = async { service.dbAddAwaitAck("devicestatus", JSONObject(), record, "") }
        runCurrent()
        NSClientService::class.java.getDeclaredField("onDisconnect").apply {
            isAccessible = true
            (get(service) as Emitter.Listener).call("transport close")
        }
        runCurrent()

        assertThat(upload.await()).isFalse()
    }

    @Test
    fun cancellationPropagatesAndLateAckStillUpdatesWorker() = runTest {
        val upload = async { service.dbAddAwaitAck("devicestatus", JSONObject(), record, "") }
        runCurrent()
        upload.cancel()
        runCurrent()
        assertThat(upload.isCancelled).isTrue()

        callbacks.single().call(JSONArray().put(JSONObject().put("_id", "server-id")))
        verify(dataWorkerStorage).enqueue(any())
    }
}
