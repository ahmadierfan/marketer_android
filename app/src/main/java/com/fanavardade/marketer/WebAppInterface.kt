package com.fanavardade.marketer

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.webkit.JavascriptInterface
import com.fanavardade.marketer.services.LocationService
import com.fanavardade.marketer.workers.LocationWatchdogWorker

class WebAppInterface(private val context: Context) {
    private val sharedPreferences: SharedPreferences =
        context.getSharedPreferences("app_prefs", Context.MODE_PRIVATE)

    @JavascriptInterface
    fun startSpeechRecognition() {
        (context as MainActivity).runOnUiThread {
            context.startSpeechInput()
        }
    }

    /**
     * صدا زده می‌شود از marketer_app's stores/auth.ts بعد از لاگین موفق —
     * برخلاف نسخهٔ بدون-auth تکنسین، این‌جا توکن واقعی JWT هم ذخیره می‌شود
     * چون endpoint ثبت موقعیت (crm/v1/company/marketer/new-location-for-tracking)
     * پشت auth:api + userPermission است.
     */
    @JavascriptInterface
    fun saveUserData(userId: String, bearerToken: String) {
        sharedPreferences.edit()
            .putString("USER_ID", userId)
            .putString("BEARER_TOKEN", bearerToken)
            .apply()

        val intent = Intent(context, LocationService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(intent)
        } else {
            context.startService(intent)
        }
        LocationWatchdogWorker.schedule(context)

        (context as? MainActivity)?.runOnUiThread {
            (context as MainActivity).checkAndRequestBatteryOptimizationExemption()
        }
    }
}
