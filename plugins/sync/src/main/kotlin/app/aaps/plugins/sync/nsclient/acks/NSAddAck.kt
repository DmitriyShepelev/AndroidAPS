package app.aaps.plugins.sync.nsclient.acks

import androidx.work.OneTimeWorkRequest
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.Event
import app.aaps.core.interfaces.rx.events.EventNSClientRestart
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.utils.receivers.DataWorkerStorage
import app.aaps.plugins.sync.nsclient.services.NSClientService
import app.aaps.plugins.sync.nsclient.workers.NSClientAddAckWorker
import io.socket.client.Ack
import org.json.JSONArray
import org.json.JSONObject

class NSAddAck(
    private val aapsLogger: AAPSLogger,
    private val rxBus: RxBus,
    private val nsClientService: NSClientService,
    private val dateUtil: DateUtil,
    private val dataWorkerStorage: DataWorkerStorage,
    val originalObject: Any? = null,
    private val onResult: ((Boolean) -> Unit)? = null
) : Event(), Ack {

    var id: String? = null
    var json: JSONObject? = null
    override fun call(vararg args: Any) {
        var accepted = false
        try {
            when (val response = args.firstOrNull()) {
                is JSONArray -> {
                    if (response.length() > 0) {
                        val record = response.getJSONObject(0)
                        id = record.getString("_id").takeIf { it.isNotBlank() }
                        if (id != null) {
                            json = record
                            processAddAck()
                            accepted = true
                        }
                    }
                }
                is JSONObject -> {
                    if (response.has("result")) {
                        val result = response.getString("result")
                        if (result.contains("Not")) rxBus.send(EventNSClientRestart())
                        else aapsLogger.debug(LTag.NSCLIENT, "DBACCESS $result")
                    }
                }
            }
        } catch (e: Exception) {
            aapsLogger.error("Unhandled exception", e)
        } finally {
            onResult?.invoke(accepted)
        }
    }

    private fun processAddAck() {
        nsClientService.lastAckTime = dateUtil.now()
        dataWorkerStorage.enqueue(
            OneTimeWorkRequest.Builder(NSClientAddAckWorker::class.java)
                .setInputData(dataWorkerStorage.storeInputData(this))
                .build()
        )
    }
}