package com.wardiyatplus.app

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val title = intent.getStringExtra("title") ?: "تنبيه الورديات بلس"
        val alarmId = intent.getStringExtra("alarm_id") ?: "alarm"
        AlarmSoundService.ensureChannels(context)
        val service = Intent(context, AlarmSoundService::class.java)
            .setAction(AlarmSoundService.ACTION_PLAY)
            .putExtra("title", title)
            .putExtra("alarm_id", alarmId)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(service)
            else context.startService(service)
        } catch (_: Exception) {
            // A visible high-importance notification is the fallback if Android/OEM
            // policy prevents starting the sound foreground service.
            AlarmSoundService.showFallbackNotification(context, title, alarmId)
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED -> {
                AlarmScheduler.restore(context)
            }
        }
    }
}
