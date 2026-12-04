package com.wardiyatplus.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

class AlarmSoundService : Service() {
    private var ringtone: Ringtone? = null
    private val handler = Handler(Looper.getMainLooper())
    private var vibrator: Vibrator? = null
    private val stopRunnable = Runnable { stopAlarmNow() }

    override fun onCreate() {
        super.onCreate()
        ensureChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopAlarmNow()
            return START_NOT_STICKY
        }

        stopPlayback()
        val title = intent?.getStringExtra("title") ?: "تنبيه الورديات بلس"
        try {
            val notification = buildForegroundNotification(this, title)
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (_: Exception) {
            stopSelf(startId)
            showFallbackNotification(this, title, intent?.getStringExtra("alarm_id") ?: "alarm")
            return START_NOT_STICKY
        }

        playAlarm()
        handler.removeCallbacks(stopRunnable)
        handler.postDelayed(stopRunnable, MAX_RING_DURATION_MS)
        return START_NOT_STICKY
    }

    private fun playAlarm() {
        try {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            if (uri != null) {
                ringtone = RingtoneManager.getRingtone(this, uri)
                ringtone?.audioAttributes = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    ringtone?.isLooping = true
                    ringtone?.volume = 1.0f
                }
                ringtone?.play()
            }
        } catch (_: Exception) {
            // Keep the foreground notification visible even if no alarm tone is configured.
        }

        try {
            vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (getSystemService(VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                (getSystemService(VIBRATOR_SERVICE) as Vibrator)
            }
            val pattern = longArrayOf(0, 700, 250, 700, 250, 700, 500)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator?.vibrate(VibrationEffect.createWaveform(pattern, 0))
            } else {
                @Suppress("DEPRECATION")
                vibrator?.vibrate(pattern, 0)
            }
        } catch (_: Exception) {
        }
    }

    private fun stopPlayback() {
        handler.removeCallbacks(stopRunnable)
        try { ringtone?.stop() } catch (_: Exception) {}
        ringtone = null
        try { vibrator?.cancel() } catch (_: Exception) {}
    }

    private fun stopAlarmNow() {
        stopPlayback()
        try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Exception) {}
        stopSelf()
    }

    override fun onDestroy() {
        stopPlayback()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_PLAY = "com.wardiyatplus.PLAY_ALARM"
        const val ACTION_STOP = "com.wardiyatplus.STOP_ALARM"
        private const val SERVICE_CHANNEL_ID = "wardiyat_plus_foreground_v2"
        private const val ALERT_CHANNEL_ID = "wardiyat_plus_alerts_v2"
        private const val NOTIFICATION_ID = 7301
        private const val MAX_RING_DURATION_MS = 120_000L

        fun areAlertNotificationsEnabled(context: Context): Boolean {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (!manager.areNotificationsEnabled()) return false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = manager.getNotificationChannel(ALERT_CHANNEL_ID)
                if (channel != null && channel.importance == NotificationManager.IMPORTANCE_NONE) return false
            }
            return true
        }

        fun ensureChannels(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

            val foregroundChannel = NotificationChannel(
                SERVICE_CHANNEL_ID,
                "تشغيل منبه الورديات",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "إشعار ثابت أثناء تشغيل صوت المنبه"
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }

            val alarmTone = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            val alertChannel = NotificationChannel(
                ALERT_CHANNEL_ID,
                "تنبيهات مواعيد الورديات والبريك",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "تنبيه احتياطي عالي الأهمية لمواعيد الوردية والبريك"
                setSound(
                    alarmTone,
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 700, 250, 700, 250, 700)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            manager.createNotificationChannel(foregroundChannel)
            manager.createNotificationChannel(alertChannel)
        }

        private fun stopPendingIntent(context: Context, requestCode: Int): PendingIntent {
            val stopIntent = Intent(context, AlarmSoundService::class.java).setAction(ACTION_STOP)
            return PendingIntent.getService(
                context,
                requestCode,
                stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        private fun buildForegroundNotification(context: Context, title: String): Notification {
            val openIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            val openPi = openIntent?.let {
                PendingIntent.getActivity(
                    context,
                    7303,
                    it,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            }
            val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Notification.Builder(context, SERVICE_CHANNEL_ID)
            } else {
                @Suppress("DEPRECATION")
                Notification.Builder(context)
            }
            builder.setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle("الورديات بلس")
                .setContentText(title)
                .setCategory(Notification.CATEGORY_ALARM)
                .setPriority(Notification.PRIORITY_HIGH)
                .setOngoing(true)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .addAction(
                    android.R.drawable.ic_media_pause,
                    "إيقاف التنبيه",
                    stopPendingIntent(context, 7302)
                )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            }
            if (openPi != null) builder.setContentIntent(openPi)
            return builder.build()
        }

        fun showFallbackNotification(context: Context, title: String, alarmId: String) {
            ensureChannels(context)
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val openIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            val openPi = openIntent?.let {
                PendingIntent.getActivity(
                    context,
                    7401,
                    it,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            }
            val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Notification.Builder(context, ALERT_CHANNEL_ID)
            } else {
                @Suppress("DEPRECATION")
                Notification.Builder(context)
            }
            builder.setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle("الورديات بلس")
                .setContentText(title)
                .setStyle(Notification.BigTextStyle().bigText(title))
                .setCategory(Notification.CATEGORY_ALARM)
                .setPriority(Notification.PRIORITY_MAX)
                .setAutoCancel(true)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .addAction(
                    android.R.drawable.ic_media_pause,
                    "إيقاف",
                    stopPendingIntent(context, 7402)
                )
            if (openPi != null) builder.setContentIntent(openPi)
            val notificationId = 8000 + (alarmId.hashCode() and 0x0fff)
            try { manager.notify(notificationId, builder.build()) } catch (_: Exception) {}
        }
    }
}
