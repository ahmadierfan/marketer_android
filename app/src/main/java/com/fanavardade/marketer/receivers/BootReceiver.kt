package com.fanavardade.marketer.receivers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.fanavardade.marketer.services.LocationService
import com.fanavardade.marketer.workers.LocationWatchdogWorker

/**
 * بعد از روشن‌شدن گوشی (یا آپدیت خودِ اپ)، اگه کاربر قبلاً لاگین بوده،
 * دوباره LocationService رو استارت می‌کنه — بدون اینکه لازم باشه
 * کاربر دستی اپ رو باز کنه.
 */
class BootReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "BootReceiver"
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED &&
            intent.action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            return
        }

        val sharedPreferences = context.getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
        val userId = sharedPreferences.getString("USER_ID", null)
        val bearerToken = sharedPreferences.getString("BEARER_TOKEN", null)
        if (userId == null || bearerToken == null) {
            Log.d(TAG, "USER_ID/BEARER_TOKEN موجود نیست، سرویس استارت نمی‌شه")
            return
        }

        Log.d(TAG, "action=${intent.action} دریافت شد، دوباره استارت LocationService")

        val serviceIntent = Intent(context, LocationService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(serviceIntent)
        } else {
            context.startService(serviceIntent)
        }
        LocationWatchdogWorker.schedule(context)
    }
}
