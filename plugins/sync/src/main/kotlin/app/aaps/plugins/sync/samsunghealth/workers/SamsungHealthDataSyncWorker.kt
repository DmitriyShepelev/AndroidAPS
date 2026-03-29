package app.aaps.plugins.sync.samsunghealth.workers

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.plugins.sync.samsunghealth.DataSyncSelectorSamsungHealth
import app.aaps.plugins.sync.samsunghealth.events.EventSamsungHealthNewLog
import app.aaps.plugins.sync.samsunghealth.events.EventSamsungHealthStatus
import app.aaps.plugins.sync.samsunghealth.models.SamsungHealthDataType
import dagger.android.DaggerApplication
import javax.inject.Inject

class SamsungHealthDataSyncWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    @Inject lateinit var dataSyncSelector: DataSyncSelectorSamsungHealth
    @Inject lateinit var aapsLogger: AAPSLogger
    @Inject lateinit var preferences: app.aaps.core.keys.Preferences

    init {
        try {
            (applicationContext as DaggerApplication).androidInjector().inject(this)
        } catch (_: Exception) {
            // WorkerFactory may fall back to reflection; injection will be missing until app is set up.
        }
    }

    override suspend fun doWork(): Result {
        return try {
            val isPeriodic = inputData.getBoolean("periodic", false)
            val syncType = if (isPeriodic) "periodic" else "manual"
            aapsLogger.info(LTag.NSCLIENT, "Samsung Health $syncType sync worker started (attempt $runAttemptCount)")
            
            dataSyncSelector.doUpload()
            
            if (isPeriodic && preferences.get(app.aaps.core.keys.BooleanKey.SamsungHealthAutoUploadEnabled)) {
                // Schedule the next run ~5 minutes later
                dataSyncSelector.startPeriodicSync()
            }

            aapsLogger.info(LTag.NSCLIENT, "Samsung Health $syncType sync worker completed")
            Result.success()
        } catch (e: Exception) {
            aapsLogger.error(LTag.NSCLIENT, "Samsung Health sync worker failed", e)
            Result.failure()
        }
    }
}
