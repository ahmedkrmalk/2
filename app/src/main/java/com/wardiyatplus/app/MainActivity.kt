package com.wardiyatplus.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : Activity() {
    private lateinit var web: WebView
    private val mainHandler = Handler(Looper.getMainLooper())
    private var pageReady = false
    private var notificationRequestInProgress = false
    private var setupDialog: AlertDialog? = null
    private var returnedFromSystemSettings = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = android.graphics.Color.rgb(13, 71, 85)
        window.navigationBarColor = android.graphics.Color.rgb(13, 71, 85)

        AlarmSoundService.ensureChannels(this)

        web = WebView(this).apply {
            setBackgroundColor(android.graphics.Color.rgb(237, 241, 244))
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.allowFileAccess = true
            settings.allowContentAccess = false
            settings.mediaPlaybackRequiresUserGesture = false
            settings.javaScriptCanOpenWindowsAutomatically = false
            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    if (url == "file:///android_asset/index.html") {
                        pageReady = true
                        publishNativeStatus()
                        mainHandler.postDelayed({ refreshWebSchedule() }, 350)
                        requestNotificationPermissionIfNeeded()
                        showInitialExactAlarmPromptIfNeeded()
                    }
                }

                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val url = request?.url ?: return true
                    // Keep the trusted bundled app inside this WebView. External links
                    // are handed to Android instead of receiving the JavaScript bridge.
                    if (url.scheme == "file" && url.path?.startsWith("/android_asset/") == true) return false
                    return try {
                        startActivity(Intent(Intent.ACTION_VIEW, url))
                        true
                    } catch (_: Exception) {
                        true
                    }
                }
            }
            addJavascriptInterface(NativeBridge(this@MainActivity), "WardiyatiNative")
        }
        setContentView(web)
        web.loadUrl("file:///android_asset/index.html")
    }

    override fun onResume() {
        super.onResume()
        if (!::web.isInitialized || !pageReady) return
        mainHandler.postDelayed({
            if (AlarmScheduler.canScheduleExactAlarms(this)) {
                AlarmScheduler.restore(this)
            }
            publishNativeStatus()
            refreshWebSchedule()
            if (returnedFromSystemSettings) {
                returnedFromSystemSettings = false
                maybePromptBatteryOptimization()
            }
        }, 450)
    }

    override fun onPause() {
        super.onPause()
    }

    @Deprecated("Deprecated in Android API; retained for compatibility with older navigation handling")
    override fun onBackPressed() {
        if (::web.isInitialized && web.canGoBack()) web.goBack() else super.onBackPressed()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        val prefs = getSharedPreferences("permission_setup", MODE_PRIVATE)
        if (prefs.getBoolean("notification_prompted", false)) return
        prefs.edit().putBoolean("notification_prompted", true).apply()
        notificationRequestInProgress = true
        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS)
    }

    @Deprecated("Deprecated in Android API; permission callback retained for broad SDK compatibility")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_NOTIFICATIONS) {
            notificationRequestInProgress = false
            publishNativeStatus()
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                Toast.makeText(this, "تم تفعيل إشعارات الورديات بلس", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "فعّل إشعارات التطبيق من الإعدادات حتى تظهر التنبيهات", Toast.LENGTH_LONG).show()
            }
            showInitialExactAlarmPromptIfNeeded()
        }
    }

    private fun showInitialExactAlarmPromptIfNeeded() {
        if (Build.VERSION.SDK_INT < 31 || AlarmScheduler.canScheduleExactAlarms(this)) {
            maybePromptBatteryOptimization()
            return
        }
        val prefs = getSharedPreferences("permission_setup", MODE_PRIVATE)
        if (prefs.getBoolean("exact_prompted", false) || isFinishing || isDestroyed) return
        if (notificationRequestInProgress) return
        prefs.edit().putBoolean("exact_prompted", true).apply()
        showDialog(
            "تفعيل المنبهات الدقيقة",
            "هذا الإذن ضروري حتى تصل تنبيهات بداية الوردية ونهايتها والبريك في موعدها، حتى أثناء قفل الشاشة ووضع توفير الطاقة. اضغط إعداد الآن واسمح للورديات بلس بالتنبيهات والمنبهات.",
            "إعداد الآن",
            { openExactAlarmSettings() },
            "لاحقًا",
            { publishNativeStatus() }
        )
    }

    private fun maybePromptBatteryOptimization() {
        if (Build.VERSION.SDK_INT < 23 || isIgnoringBatteryOptimizations()) return
        if (Build.VERSION.SDK_INT >= 31 && !AlarmScheduler.canScheduleExactAlarms(this)) return
        val prefs = getSharedPreferences("permission_setup", MODE_PRIVATE)
        if (prefs.getBoolean("battery_prompted", false) || isFinishing || isDestroyed) return
        if (setupDialog?.isShowing == true) return
        prefs.edit().putBoolean("battery_prompted", true).apply()
        showDialog(
            "السماح بالعمل في الخلفية",
            "استثناء التطبيق من تحسين البطارية موصى به لمنع بعض هواتف أندرويد من إيقافه في الخلفية. هذا الإعداد اختياري، لكنه يساعد على موثوقية التنبيهات.",
            "السماح",
            { requestBatteryOptimizationExemption() },
            "ليس الآن",
            { publishNativeStatus() }
        )
    }

    private fun showDialog(
        title: String,
        message: String,
        positiveText: String,
        positive: () -> Unit,
        negativeText: String,
        negative: () -> Unit
    ) {
        if (isFinishing || isDestroyed) return
        setupDialog?.dismiss()
        setupDialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(positiveText) { _, _ -> positive() }
            .setNegativeButton(negativeText) { _, _ -> negative() }
            .create()
        setupDialog?.show()
    }

    private fun openExactAlarmSettings() {
        if (Build.VERSION.SDK_INT < 31 || AlarmScheduler.canScheduleExactAlarms(this)) {
            publishNativeStatus()
            return
        }
        returnedFromSystemSettings = true
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")))
        } catch (_: Exception) {
            openAppDetailsSettings()
        }
    }

    private fun requestBatteryOptimizationExemption() {
        if (Build.VERSION.SDK_INT < 23 || isIgnoringBatteryOptimizations()) return
        returnedFromSystemSettings = true
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        } catch (_: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (_: Exception) {
                openAppDetailsSettings()
            }
        }
    }

    private fun openNotificationSettings() {
        returnedFromSystemSettings = true
        try {
            val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            startActivity(intent)
        } catch (_: Exception) {
            openAppDetailsSettings()
        }
    }

    private fun openAppDetailsSettings() {
        returnedFromSystemSettings = true
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        } catch (_: Exception) {
            Toast.makeText(this, "افتح إعدادات التطبيق يدويًا وفعّل التنبيهات", Toast.LENGTH_LONG).show()
        }
    }

    private fun openAlarmSettingsFromBanner() {
        when {
            !hasNotificationPermission() -> openNotificationSettings()
            Build.VERSION.SDK_INT >= 31 && !AlarmScheduler.canScheduleExactAlarms(this) -> openExactAlarmSettings()
            !AlarmScheduler.isScheduleInstalled(this) -> {
                refreshWebSchedule()
                publishNativeStatus()
            }
            Build.VERSION.SDK_INT >= 23 && !isIgnoringBatteryOptimizations() -> requestBatteryOptimizationExemption()
            else -> Toast.makeText(this, "إشعارات ومنبهات الورديات بلس مفعّلة", Toast.LENGTH_SHORT).show()
        }
    }

    private fun hasNotificationPermission(): Boolean {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return false
        }
        return AlarmSoundService.areAlertNotificationsEnabled(this)
    }

    private fun isIgnoringBatteryOptimizations(): Boolean {
        if (Build.VERSION.SDK_INT < 23) return true
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    private fun publishNativeStatus() {
        if (!::web.isInitialized || !pageReady) return
        val status = JSONObject()
            .put("notifications", hasNotificationPermission())
            .put("exactAlarms", AlarmScheduler.canScheduleExactAlarms(this))
            .put("batteryExempt", isIgnoringBatteryOptimizations())
            .put("scheduleReady", AlarmScheduler.isScheduleInstalled(this))
            .put("api", Build.VERSION.SDK_INT)
        val js = "window.onNativeStatus && window.onNativeStatus(${JSONObject.quote(status.toString())})"
        web.post { web.evaluateJavascript(js, null) }
    }

    private fun refreshWebSchedule() {
        if (!::web.isInitialized || !pageReady) return
        web.evaluateJavascript("try{scheduleNativeEvents()}catch(e){}", null)
    }

    private fun stopNativeAlarm() {
        val intent = Intent(this, AlarmSoundService::class.java).setAction(AlarmSoundService.ACTION_STOP)
        try {
            startService(intent)
        } catch (_: Exception) {
            stopService(Intent(this, AlarmSoundService::class.java))
        }
    }

    inner class NativeBridge(private val activity: MainActivity) {
        @JavascriptInterface
        fun scheduleEvents(json: String): String {
            return try {
                val ok = AlarmScheduler.replace(activity, JSONArray(json))
                if (ok) "scheduled" else "exact_permission_missing_or_schedule_failed"
            } catch (_: Exception) {
                "schedule_failed"
            }
        }

        @JavascriptInterface
        fun stopAlarm() {
            activity.runOnUiThread { activity.stopNativeAlarm() }
        }

        @JavascriptInterface
        fun onAppReady() {
            AlarmSoundService.ensureChannels(activity)
            activity.runOnUiThread { activity.publishNativeStatus() }
        }

        @JavascriptInterface
        fun openAlarmSettings() {
            activity.runOnUiThread { activity.openAlarmSettingsFromBanner() }
        }
    }

    companion object {
        private const val REQUEST_NOTIFICATIONS = 501
    }
}
