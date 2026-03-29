package app.aaps.plugins.sync.samsunghealth

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.rx.AapsSchedulers
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.utils.fabric.FabricPrivacy
import app.aaps.core.keys.IntKey
import app.aaps.plugins.sync.R
import app.aaps.plugins.sync.samsunghealth.events.EventSamsungHealthNewLog
import app.aaps.plugins.sync.samsunghealth.events.EventSamsungHealthStatus
import dagger.android.support.DaggerFragment
import io.reactivex.rxjava3.disposables.CompositeDisposable
import io.reactivex.rxjava3.kotlin.plusAssign
import javax.inject.Inject

class SamsungHealthFragment : DaggerFragment() {

    @Inject lateinit var aapsLogger: AAPSLogger
    @Inject lateinit var rxBus: RxBus
    @Inject lateinit var aapsSchedulers: AapsSchedulers
    @Inject lateinit var fabricPrivacy: FabricPrivacy
    @Inject lateinit var samsungHealthPlugin: SamsungHealthPlugin
    @Inject lateinit var preferences: app.aaps.core.keys.Preferences

    private lateinit var statusText: TextView
    private lateinit var queueText: TextView
    private lateinit var logText: TextView
    private lateinit var syncNowButton: Button
    private lateinit var clearLogsButton: Button
    private lateinit var autoUploadCheckbox: android.widget.CheckBox
    private lateinit var intervalDisplayText: TextView
    private lateinit var nextSyncContainer: LinearLayout
    private lateinit var nextSyncTimeText: TextView

    private val disposable = CompositeDisposable()
    private val logEntries = mutableListOf<String>()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        return inflater.inflate(R.layout.samsung_health_fragment, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        statusText = view.findViewById(R.id.samsung_health_status)
        queueText = view.findViewById(R.id.samsung_health_queue)
        logText = view.findViewById(R.id.samsung_health_log)
        autoUploadCheckbox = view.findViewById(R.id.samsung_health_auto_upload)
        syncNowButton = view.findViewById(R.id.samsung_health_sync_now)
        clearLogsButton = view.findViewById(R.id.samsung_health_clear_logs)
        intervalDisplayText = view.findViewById(R.id.samsung_health_interval_display)
        nextSyncContainer = view.findViewById(R.id.samsung_health_next_sync_container)
        nextSyncTimeText = view.findViewById(R.id.samsung_health_next_sync_time)

        setupClickListeners()
        setupRxBusSubscriptions()
        updateIntervalDisplay()
    }

    override fun onResume() {
        super.onResume()
        // Provide activity to plugin for permission requests
        samsungHealthPlugin.setCurrentActivity(activity)
        updateIntervalDisplay()
    }

    override fun onPause() {
        super.onPause()
        // Clear activity reference when fragment is not visible
        samsungHealthPlugin.setCurrentActivity(null)
    }

    private fun setupClickListeners() {
        // Initialize checkbox state from preferences
        autoUploadCheckbox.isChecked = preferences.get(app.aaps.core.keys.BooleanKey.SamsungHealthAutoUploadEnabled)
        updateAutoSyncUI(autoUploadCheckbox.isChecked)
        
        autoUploadCheckbox.setOnCheckedChangeListener { _, isChecked ->
            preferences.put(app.aaps.core.keys.BooleanKey.SamsungHealthAutoUploadEnabled, isChecked)
            updateAutoSyncUI(isChecked)
            if (isChecked) {
                samsungHealthPlugin.startPeriodicSync()
                rxBus.send(EventSamsungHealthNewLog("SYNC", "Auto-sync enabled"))
            } else {
                samsungHealthPlugin.stopPeriodicSync()
                rxBus.send(EventSamsungHealthNewLog("SYNC", "Auto-sync disabled"))
            }
        }

        syncNowButton.setOnClickListener {
            aapsLogger.info(LTag.NSCLIENT, "Manual sync triggered from fragment")
            rxBus.send(EventSamsungHealthNewLog("SYNC", "Manual sync started"))
            
            // Trigger actual sync through the plugin
            try {
                samsungHealthPlugin.doUpload()
                rxBus.send(EventSamsungHealthNewLog("SYNC", "Sync request sent"))
            } catch (e: Exception) {
                aapsLogger.error(LTag.NSCLIENT, "Failed to trigger manual sync", e)
                rxBus.send(EventSamsungHealthNewLog("ERROR", "Sync failed: ${e.message}"))
            }
        }

        clearLogsButton.setOnClickListener {
            logEntries.clear()
            updateLogDisplay()
            samsungHealthPlugin.clearLogs()
            rxBus.send(EventSamsungHealthNewLog("CLEAR", "Logs cleared"))
        }
    }

    private fun updateAutoSyncUI(isEnabled: Boolean) {
        if (isEnabled) {
            nextSyncContainer.visibility = View.VISIBLE
            val interval = preferences.get(IntKey.SamsungHealthSyncInterval)
            nextSyncTimeText.text = "~$interval min"
        } else {
            nextSyncContainer.visibility = View.GONE
        }
    }

    private fun updateIntervalDisplay() {
        val interval = preferences.get(IntKey.SamsungHealthSyncInterval)
        intervalDisplayText.text = "$interval min"
        updateAutoSyncUI(autoUploadCheckbox.isChecked)
    }

    private fun setupRxBusSubscriptions() {
        disposable += rxBus
            .toObservable(EventSamsungHealthStatus::class.java)
            .observeOn(aapsSchedulers.main)
            .subscribe({ event ->
                updateStatus(event)
            }, fabricPrivacy::logException)

        disposable += rxBus
            .toObservable(EventSamsungHealthNewLog::class.java)
            .observeOn(aapsSchedulers.main)
            .subscribe({ event ->
                addLogEntry(event)
            }, fabricPrivacy::logException)
    }

    private fun updateStatus(event: EventSamsungHealthStatus) {
        statusText.text = event.status
        statusText.setTextColor(
            if (event.isConnected) {
                android.graphics.Color.parseColor("#4CAF50") // Green
            } else {
                android.graphics.Color.parseColor("#F44336") // Red
            }
        )
        queueText.text = event.queueSize.toString()
    }

    private fun addLogEntry(event: EventSamsungHealthNewLog) {
        val timestamp = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault())
            .format(java.util.Date())
        val logEntry = "[$timestamp] ${event.action}: ${event.log}"
        
        logEntries.add(logEntry)
        
        // Keep only last 100 entries
        if (logEntries.size > 100) {
            logEntries.removeAt(0)
        }
        
        updateLogDisplay()
    }

    private fun updateLogDisplay() {
        logText.text = logEntries.joinToString("\n")
        
        // Scroll to bottom
        logText.post {
            val scrollView = logText.parent as? android.widget.ScrollView
            scrollView?.fullScroll(View.FOCUS_DOWN)
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        disposable.clear()
    }
}
