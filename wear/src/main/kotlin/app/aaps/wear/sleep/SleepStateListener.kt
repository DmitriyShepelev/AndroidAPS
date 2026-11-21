package app.aaps.wear.sleep

import android.content.Context
import android.os.Build
import androidx.annotation.VisibleForTesting
import androidx.health.services.client.HealthServices
import androidx.health.services.client.PassiveListenerCallback
import androidx.health.services.client.PassiveMonitoringClient
import androidx.health.services.client.data.PassiveListenerConfig
import androidx.health.services.client.data.UserActivityInfo
import androidx.health.services.client.data.UserActivityState
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.rx.weardata.EventData
import app.aaps.core.interfaces.rx.weardata.EventData.ActionSleepState.SleepState
import app.aaps.wear.comm.IntentWearToMobile
import io.reactivex.rxjava3.disposables.Disposable
import java.util.concurrent.Executors

/**
 * Detects whether the user is asleep using the Wear OS Health Services user activity state
 * (supported e.g. by Samsung Galaxy Watch4 and newer) and sends it to the phone.
 *
 * Health Services only reports state changes, so the last known state is re-sent every
 * [KEEP_ALIVE_MILLIS] to let the phone detect stale data (e.g. watch disconnected).
 * The keep-alive uses [KeepAliveAlarm] because in-process timers stop while the watch sleeps.
 * When the state becomes unknown or monitoring stops (permission lost), keep-alives stop
 * so the phone's data goes stale instead of reporting an outdated state as current.
 */
class SleepStateListener(
    private val ctx: Context,
    private val aapsLogger: AAPSLogger,
    private val keepAliveAlarm: KeepAliveAlarm = KeepAliveAlarm(ctx),
) : Disposable {

    private val device = (Build.MANUFACTURER ?: "unknown") + " " + (Build.MODEL ?: "unknown")
    private var client: PassiveMonitoringClient? = null
    @Volatile private var disposed = false

    @Volatile private var lastState: SleepState? = null
    @Volatile private var lastStateChangeTime: Long = 0L

    @VisibleForTesting
    var sendSleepState: (EventData.ActionSleepState) -> Unit = { state -> ctx.startService(IntentWearToMobile(ctx, state)) }

    private val callback = object : PassiveListenerCallback {
        override fun onRegistered() {
            aapsLogger.info(LTag.WEAR, "Sleep state listener registered")
        }

        override fun onRegistrationFailed(throwable: Throwable) {
            aapsLogger.error(LTag.WEAR, "Sleep state listener registration failed", throwable)
            invalidate()
        }

        override fun onUserActivityInfoReceived(info: UserActivityInfo) {
            onUserActivityState(info.userActivityState, info.stateChangeTime.toEpochMilli(), System.currentTimeMillis())
        }

        override fun onPermissionLost() {
            aapsLogger.warn(LTag.WEAR, "Sleep state listener lost ACTIVITY_RECOGNITION permission")
            invalidate()
        }
    }

    init {
        aapsLogger.info(LTag.WEAR, "Create ${javaClass.simpleName}")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) register()
        else aapsLogger.warn(LTag.WEAR, "Health Services not available on API ${Build.VERSION.SDK_INT}, sleep detection disabled")
        keepAliveAlarm.schedule(KEEP_ALIVE_MILLIS)
    }

    private fun register() {
        try {
            val passiveClient = HealthServices.getClient(ctx).passiveMonitoringClient
            client = passiveClient
            val capabilities = passiveClient.getCapabilitiesAsync()
            capabilities.addListener({
                                         try {
                                             val supported = capabilities.get().supportedUserActivityStates
                                             aapsLogger.info(LTag.WEAR, "Supported user activity states: $supported")
                                             if (UserActivityState.USER_ACTIVITY_ASLEEP !in supported)
                                                 aapsLogger.warn(LTag.WEAR, "This watch does not report sleep state")
                                         } catch (e: Exception) {
                                             aapsLogger.error(LTag.WEAR, "Cannot get Health Services capabilities", e)
                                         }
                                     }, executor)
            val config = PassiveListenerConfig.builder()
                .setShouldUserActivityInfoBeRequested(true)
                .build()
            passiveClient.setPassiveListenerCallback(config, executor, callback)
        } catch (e: Exception) {
            aapsLogger.error(LTag.WEAR, "Cannot register sleep state listener", e)
        }
    }

    @VisibleForTesting
    fun onUserActivityState(userActivityState: UserActivityState, stateChangeTime: Long, now: Long) {
        val state = when (userActivityState) {
            UserActivityState.USER_ACTIVITY_ASLEEP   -> SleepState.ASLEEP
            UserActivityState.USER_ACTIVITY_PASSIVE,
            UserActivityState.USER_ACTIVITY_EXERCISE -> SleepState.AWAKE

            else                                     -> {
                aapsLogger.info(LTag.WEAR, "User activity state $userActivityState, sleep state unknown")
                invalidate()
                return
            }
        }
        if (state == lastState) return
        lastState = state
        lastStateChangeTime = stateChangeTime
        send(now)
    }

    /** Stops keep-alives so the phone treats the last reported state as stale. */
    private fun invalidate() {
        lastState = null
    }

    /** Called by the keep-alive alarm: re-sends the last valid state and re-arms the alarm. */
    fun resend(now: Long) {
        if (disposed) return
        send(now)
        keepAliveAlarm.schedule(KEEP_ALIVE_MILLIS)
    }

    private fun send(now: Long) {
        val state = lastState ?: return
        val event = EventData.ActionSleepState(now, lastStateChangeTime, state, device)
        aapsLogger.info(LTag.WEAR, "Send sleep state $event")
        sendSleepState(event)
    }

    override fun isDisposed() = disposed

    override fun dispose() {
        aapsLogger.info(LTag.WEAR, "Dispose ${javaClass.simpleName}")
        disposed = true
        keepAliveAlarm.cancel()
        client?.clearPassiveListenerCallbackAsync()
        client = null
    }

    companion object {

        @VisibleForTesting const val KEEP_ALIVE_MILLIS = 15 * 60_000L
        private val executor = Executors.newSingleThreadExecutor()
    }
}
