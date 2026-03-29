package app.aaps.plugins.sync.meallogger

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.RingtoneManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import app.aaps.plugins.sync.R

/**
 * BroadcastReceiver that handles insulin timer alarms.
 * Shows a notification and vibrates when it's time to eat after pre-bolusing.
 */
class InsulinTimerReceiver : BroadcastReceiver() {

    companion object {
        const val CHANNEL_ID = "insulin_timer_channel"
        const val NOTIFICATION_ID = 98765
    }

    override fun onReceive(context: Context, intent: Intent) {
        val minutes = intent.getIntExtra("minutes", 0)
        val insulinTypes = intent.getStringExtra("insulinTypes") ?: "Insulin"
        
        // Create notification channel (required for Android 8.0+)
        createNotificationChannel(context)
        
        // Vibrate to get attention
        vibrateDevice(context)
        
        // Show notification
        showNotification(context, minutes, insulinTypes)
    }
    
    private fun createNotificationChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val name = "Insulin Timer"
            val descriptionText = "Alerts when it's time to eat after taking insulin"
            val importance = NotificationManager.IMPORTANCE_HIGH
            val channel = NotificationChannel(CHANNEL_ID, name, importance).apply {
                description = descriptionText
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 500, 200, 500, 200, 500)
            }
            
            val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            notificationManager.createNotificationChannel(channel)
        }
    }
    
    private fun vibrateDevice(context: Context) {
        try {
            val vibrationPattern = longArrayOf(0, 500, 200, 500, 200, 500, 200, 500)
            
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vibratorManager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                val vibrator = vibratorManager?.defaultVibrator
                vibrator?.vibrate(VibrationEffect.createWaveform(vibrationPattern, -1))
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                @Suppress("DEPRECATION")
                val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                vibrator?.vibrate(VibrationEffect.createWaveform(vibrationPattern, -1))
            } else {
                @Suppress("DEPRECATION")
                val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                @Suppress("DEPRECATION")
                vibrator?.vibrate(vibrationPattern, -1)
            }
        } catch (e: Exception) {
            // Ignore vibration errors
        }
    }
    
    private fun showNotification(context: Context, minutes: Int, insulinTypes: String) {
        // Create an intent to open the app when notification is tapped
        val openAppIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
        val pendingIntent = openAppIntent?.let {
            PendingIntent.getActivity(
                context, 
                0, 
                it, 
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
        
        // Get alarm sound
        val alarmSound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        
        // Use unique notification ID based on minutes to support multiple notifications
        val notificationId = NOTIFICATION_ID + minutes
        
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_meal_logger)  // Use meal logger icon
            .setContentTitle("⏰ Time to Eat!")
            .setContentText("$insulinTypes was taken $minutes minutes ago. Time to start your meal!")
            .setStyle(NotificationCompat.BigTextStyle()
                .bigText("$insulinTypes was taken $minutes minutes ago.\n\nTime to start your meal to match the insulin action!"))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setSound(alarmSound)
            .setVibrate(longArrayOf(0, 500, 200, 500, 200, 500))
            .setContentIntent(pendingIntent)
            .build()
        
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.notify(notificationId, notification)
    }
}
