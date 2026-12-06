package app.aaps.pump.omnipod.dash.ui

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.RingtoneManager
import androidx.core.app.NotificationCompat
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.notifications.NotificationHolder
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.ui.IconsProvider
import app.aaps.pump.omnipod.dash.R
import javax.inject.Inject

class DashZeroReservoirNotification @Inject constructor(
    private val context: Context,
    private val rh: ResourceHelper,
    private val iconsProvider: IconsProvider,
    private val notificationHolder: NotificationHolder,
    private val logger: AAPSLogger
) {

    @SuppressLint("MissingPermission") // Checked via areNotificationsEnabled().
    fun show(): Boolean {
        try {
            val manager = context.getSystemService(NotificationManager::class.java)
            if (!manager.areNotificationsEnabled()) {
                logger.debug(LTag.NOTIFICATION, "DASH zero reservoir: Android notifications are disabled")
                return false
            }
            val channel = NotificationChannel(CHANNEL_ID, rh.gs(R.string.omnipod_dash_zero_reservoir_title), NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM), AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
                enableVibration(true)
            }
            manager.createNotificationChannel(channel)
            if (manager.getNotificationChannel(CHANNEL_ID)?.importance == NotificationManager.IMPORTANCE_NONE) {
                logger.debug(LTag.NOTIFICATION, "DASH zero reservoir: notification channel is disabled")
                return false
            }
            val message = rh.gs(R.string.omnipod_dash_zero_reservoir_message)
            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(iconsProvider.getNotificationIcon())
                .setContentTitle(rh.gs(R.string.omnipod_dash_zero_reservoir_title))
                .setContentText(message)
                .setStyle(NotificationCompat.BigTextStyle().bigText(message))
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setContentIntent(notificationHolder.openAppIntent(context))
                .setAutoCancel(true)
                .build()
            manager.notify(CHANNEL_ID, NOTIFICATION_ID, notification)
            return true
        } catch (e: SecurityException) {
            logger.error(LTag.NOTIFICATION, "Failed to post DASH zero-reservoir notification", e)
            return false
        }
    }

    fun dismiss() {
        try {
            context.getSystemService(NotificationManager::class.java).cancel(CHANNEL_ID, NOTIFICATION_ID)
        } catch (e: SecurityException) {
            logger.error(LTag.NOTIFICATION, "Failed to dismiss DASH zero-reservoir notification", e)
        }
    }

    private companion object {

        const val CHANNEL_ID = "AndroidAPS-DASH-Reservoir"
        const val NOTIFICATION_ID = 1
    }
}
