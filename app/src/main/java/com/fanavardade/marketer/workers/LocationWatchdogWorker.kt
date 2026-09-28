package com.fanavardade.marketer.workers

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.fanavardade.marketer.services.LocationService
import java.util.concurrent.TimeUnit

/**
 * شبکهٔ ایمنی برای «کشته‌شدن خاموش» LocationService بین دو بار چک —
 * چیزی که خودِ START_STICKY/stopWithTask=false تضمینش نمی‌کنه (مثلاً وقتی OEM کل پردازه رو می‌کشه).
 * هر ۱۵ دقیقه (کمینهٔ مجاز WorkManager) چک می‌کنه سرویس در حال اجراست یا نه،
 * و اگه کاربر لاگین بوده ولی سرویس نبود، دوباره استارتش می‌کنه.
 */
class LocationWatchdogWorker(context: Context, params: WorkerParameters) :
    CoroutineWorker(context, params) {

    companion object {
        private const val TAG = "LocationWatchdog"
        private const val WORK_NAME = "location_watchdog"

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<LocationWatchdogWorker>(15, TimeUnit.MINUTES).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }
    }

    @Suppress("DEPRECATION")
    private fun isLocationServiceRunning(): Boolean {
        val activityManager =
            applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        return activityManager.getRunningServices(Int.MAX_VALUE).any {
            it.service.className == LocationService::class.java.name
        }
    }

    override suspend fun doWork(): Result {
        val sharedPreferences = applicationContext.getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
        val userId = sharedPreferences.getString("USER_ID", null) ?: return Result.success()

        if (isLocationServiceRunning()) {
            Log.d(TAG, "سرویس موقعیت در حال اجراست، کاری لازم نیست")
            return Result.success()
        }

        Log.d(TAG, "سرویس موقعیت در حال اجرا نبود، دوباره استارتش می‌کنیم")
        val intent = Intent(applicationContext, LocationService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            applicationContext.startForegroundService(intent)
        } else {
            applicationContext.startService(intent)
        }
        return Result.success()
    }
}
