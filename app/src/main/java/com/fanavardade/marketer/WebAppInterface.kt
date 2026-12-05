package com.fanavardade.marketer

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.provider.Settings
import android.webkit.JavascriptInterface
import androidx.core.content.ContextCompat
import com.fanavardade.marketer.utils.DutyState
import com.fanavardade.marketer.utils.MockLocationDetector

/**
 * پل JS ↔ Kotlin برای marketer_app (window.AndroidApp). همتای سمت وب:
 * marketer_app/web/composables/useNativeBridge.ts — هر تغییری را در هر دو بده.
 */
class WebAppInterface(private val context: Context) {
    private val sharedPreferences: SharedPreferences =
        context.getSharedPreferences("app_prefs", Context.MODE_PRIVATE)

    private fun activity(): MainActivity? = context as? MainActivity

    @JavascriptInterface
    fun startSpeechRecognition() {
        activity()?.runOnUiThread { activity()?.startSpeechInput() }
    }

    /**
     * صدا زده می‌شود از marketer_app's stores/auth.ts بعد از لاگین موفق. فقط توکن ذخیره می‌شود —
     * ردیابی دیگر با لاگین شروع نمی‌شود، فقط با «شروع کار» (startDuty). اگر بازاریاب از قبل
     * در حال کار بوده (توکن تازه بعد از لاگین مجدد)، سرویس با توکن جدید ادامه می‌دهد.
     */
    @JavascriptInterface
    fun saveUserData(userId: String, bearerToken: String) {
        sharedPreferences.edit()
            .putString("USER_ID", userId)
            .putString("BEARER_TOKEN", bearerToken)
            .apply()
        if (DutyState.isOnDuty(context)) {
            context.stopService(Intent(context, com.fanavardade.marketer.services.LocationService::class.java))
            DutyState.ensureRunning(context)
        }
    }

    /** خروج از حساب: توقف ردیابی + پاک کردن توکن ذخیره‌شده */
    @JavascriptInterface
    fun clearUserData() {
        DutyState.stop(context)
        sharedPreferences.edit().remove("USER_ID").remove("BEARER_TOKEN").apply()
    }

    /** دکمهٔ «شروع کار» (بعد از ثبت موفق شیفت در سرور) */
    @JavascriptInterface
    fun startDuty() {
        DutyState.start(context)
        activity()?.runOnUiThread { activity()?.checkAndRequestBatteryOptimizationExemption() }
    }

    /** دکمهٔ «پایان کار» یا وقتی سرور می‌گوید شیفت بسته است */
    @JavascriptInterface
    fun stopDuty() {
        DutyState.stop(context)
    }

    @JavascriptInterface
    fun isDutyRunning(): Boolean = DutyState.isOnDuty(context)

    @JavascriptInterface
    fun isGpsEnabled(): Boolean {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        return try {
            lm.isProviderEnabled(LocationManager.GPS_PROVIDER)
        } catch (e: Exception) {
            false
        }
    }

    @JavascriptInterface
    fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** «همیشه مجاز» — لازم برای ثبت موقعیت وقتی اپ بسته است (اندروید ۱۰+) */
    @JavascriptInterface
    fun hasBackgroundLocationPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return hasLocationPermission()
        return ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED
    }

    @JavascriptInterface
    fun requestLocationPermission() {
        activity()?.runOnUiThread { activity()?.requestLocationPermissions() }
    }

    /**
     * وضعیت کامل آماده‌سازی گوشی برای چک‌لیست صفحهٔ اصلی marketer_app (JSON):
     * اجازه‌ها، GPS، باتری، Autostart و برنامه‌های موقعیت جعلی نصب‌شده.
     */
    @JavascriptInterface
    fun getSetupStatus(): String {
        val pm = context.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
        val notifications = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        else androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled()
        val mockApps = MockLocationDetector.installedMockApps(context)
        val json = org.json.JSONObject()
            .put("fineLocation", hasLocationPermission())
            .put("backgroundLocation", hasBackgroundLocationPermission())
            .put("gpsEnabled", isGpsEnabled())
            .put("notifications", notifications)
            .put("batteryOptimizationIgnored", pm.isIgnoringBatteryOptimizations(context.packageName))
            .put("hasAutostartSettings", com.fanavardade.marketer.utils.OemAutostartHelper.getAutostartIntent(context) != null)
            .put("autostartGuideShown", sharedPreferences.getBoolean("oem_autostart_prompt_shown", false))
            .put("manufacturer", Build.MANUFACTURER)
        val apps = org.json.JSONArray()
        mockApps.forEach { apps.put(org.json.JSONObject().put("label", it.label).put("active", it.active)) }
        json.put("mockApps", apps)
        return json.toString()
    }

    @JavascriptInterface
    fun requestNotificationPermission() {
        activity()?.runOnUiThread {
            val act = activity() ?: return@runOnUiThread
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                act.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS).not() &&
                sharedPreferences.getBoolean("notif_requested", false)) act.openAppSettings()
            else {
                sharedPreferences.edit().putBoolean("notif_requested", true).apply()
                act.requestNotificationPermission()
            }
        }
    }

    @JavascriptInterface
    fun requestBatteryExemption() {
        activity()?.runOnUiThread { activity()?.checkAndRequestBatteryOptimizationExemption() }
    }

    @JavascriptInterface
    fun openAutostartSettings(): Boolean {
        var ok = false
        activity()?.let { ok = it.openAutostartSettings() }
        return ok
    }

    @JavascriptInterface
    fun openAppSettings() {
        activity()?.runOnUiThread { activity()?.openAppSettings() }
    }

    @JavascriptInterface
    fun openLocationSettings() {
        context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
