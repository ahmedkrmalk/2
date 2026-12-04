package com.wardiyatplus.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

/**
 * All user-visible reminders are owned by Android AlarmManager, not by WebView timers.
 * Events are persisted so they can be recreated after reboot or permission changes.
 */
object AlarmScheduler {
    private const val PREFS = "native_alarm_schedule"
    private const val JSON = "events_json"
    private const val IDS = "scheduled_ids"
    private const val SCHEDULED = "schedule_installed"
    private const val MAX_EVENTS = 250
    private val lock = Any()

    /** Returns true only when exact alarms are permitted and every event was scheduled. */
    fun replace(context: Context, events: JSONArray): Boolean = synchronized(lock) {
        replaceLocked(context.applicationContext, events)
    }

    private fun replaceLocked(app: Context, events: JSONArray): Boolean {
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val alarmManager = app.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val now = System.currentTimeMillis()
        val valid = JSONArray()
        val ids = linkedSetOf<String>()
        val seen = hashSetOf<String>()

        for (i in 0 until minOf(events.length(), MAX_EVENTS)) {
            val item = events.optJSONObject(i) ?: continue
            val id = item.optString("id", "").take(120)
            val wall = item.optJSONObject("wall")
            val at = wall?.let { localWallTimeMillis(it) } ?: item.optLong("at", 0L)
            if (id.isBlank() || !seen.add(id) || at <= now + 1_500L) continue

            val title = item.optString("title", "تنبيه الورديات بلس").take(240)
            val clean = JSONObject()
                .put("id", id)
                .put("at", at)
                .put("title", title)
            if (wall != null) clean.put("wall", wall)
            valid.put(clean)
            ids.add(id)
        }

        val encoded = valid.toString()
        val hasExactAccess = canScheduleExactAlarms(alarmManager)

        // Avoid cancelling and re-creating dozens of entries every minute when the
        // WebView submits an unchanged schedule.
        if (prefs.getString(JSON, null) == encoded && prefs.getBoolean(SCHEDULED, false) && hasExactAccess) {
            return true
        }

        cancelStoredAlarms(app, alarmManager, prefs)
        // Keep the pending schedule even when permission is missing. It can be
        // installed as soon as the user grants exact-alarm access.
        prefs.edit()
            .putString(JSON, encoded)
            .putStringSet(IDS, ids)
            .putBoolean(SCHEDULED, false)
            .apply()

        if (!hasExactAccess) return false

        try {
            for (i in 0 until valid.length()) {
                val item = valid.getJSONObject(i)
                schedule(
                    app,
                    alarmManager,
                    item.getString("id"),
                    item.getLong("at"),
                    item.getString("title")
                )
            }
        } catch (_: Exception) {
            // Do not leave an unpredictable partially-installed set.
            ids.forEach { cancelOne(app, alarmManager, it) }
            prefs.edit().putBoolean(SCHEDULED, false).apply()
            return false
        }

        prefs.edit().putBoolean(SCHEDULED, true).apply()
        return true
    }

    fun restore(context: Context): Boolean = synchronized(lock) {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val json = prefs.getString(JSON, null) ?: return@synchronized false
        try {
            // AlarmManager entries do not survive a reboot, and Android cancels exact
            // alarms when exact-alarm access is revoked. Force a fresh installation.
            prefs.edit().putBoolean(SCHEDULED, false).apply()
            replaceLocked(app, JSONArray(json))
        } catch (_: Exception) {
            false
        }
    }

    fun isScheduleInstalled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(SCHEDULED, false)
    }

    fun canScheduleExactAlarms(context: Context): Boolean {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        return canScheduleExactAlarms(alarmManager)
    }

    private fun canScheduleExactAlarms(alarmManager: AlarmManager): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()
    }

    /** Rebuilds a stored local clock time in the device's current time zone. */
    private fun localWallTimeMillis(wall: JSONObject): Long? {
        val year = wall.optInt("y", -1)
        val month = wall.optInt("mo", -1)
        val day = wall.optInt("day", -1)
        val hour = wall.optInt("h", -1)
        val minute = wall.optInt("mi", -1)
        val second = wall.optInt("sec", 0)
        val millisecond = wall.optInt("ms", 0)
        if (year < 2000 || month !in 0..11 || day !in 1..31 || hour !in 0..23 ||
            minute !in 0..59 || second !in 0..59 || millisecond !in 0..999
        ) return null

        return try {
            Calendar.getInstance().apply {
                isLenient = true
                set(Calendar.YEAR, year)
                set(Calendar.MONTH, month)
                set(Calendar.DAY_OF_MONTH, day)
                set(Calendar.HOUR_OF_DAY, hour)
                set(Calendar.MINUTE, minute)
                set(Calendar.SECOND, second)
                set(Calendar.MILLISECOND, millisecond)
            }.timeInMillis
        } catch (_: Exception) {
            null
        }
    }

    private fun schedule(context: Context, alarmManager: AlarmManager, id: String, at: Long, title: String) {
        val alarmIntent = alarmIntent(context, id, title)
        val alarmPendingIntent = PendingIntent.getBroadcast(
            context,
            0,
            alarmIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val showIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: Intent(context, MainActivity::class.java)
        val showPendingIntent = PendingIntent.getActivity(
            context,
            9001,
            showIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // AlarmClock alarms are exact, wake the device from idle, and identify the
        // app's next reminder in Android's system alarm UI.
        alarmManager.setAlarmClock(
            AlarmManager.AlarmClockInfo(at, showPendingIntent),
            alarmPendingIntent
        )
    }

    private fun alarmIntent(context: Context, id: String, title: String): Intent {
        return Intent(context, AlarmReceiver::class.java).apply {
            action = "${context.packageName}.ALARM"
            data = Uri.parse("wardiyatplus://alarm/${Uri.encode(id)}")
            putExtra("title", title)
            putExtra("alarm_id", id)
        }
    }

    private fun cancelStoredAlarms(
        context: Context,
        alarmManager: AlarmManager,
        prefs: android.content.SharedPreferences
    ) {
        val oldIds = prefs.getStringSet(IDS, emptySet())?.toSet() ?: emptySet()
        oldIds.forEach { cancelOne(context, alarmManager, it) }
    }

    private fun cancelOne(context: Context, alarmManager: AlarmManager, id: String) {
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            0,
            alarmIntent(context, id, ""),
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )
        if (pendingIntent != null) {
            alarmManager.cancel(pendingIntent)
            pendingIntent.cancel()
        }
    }
}
