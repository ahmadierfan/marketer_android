package com.fanavardade.marketer.utils

import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.fanavardade.marketer.services.LocationService
import com.fanavardade.marketer.workers.LocationWatchdogWorker

/**
 * «در حال کار» بودن بازاریاب — تنها منبع حقیقت سمت گوشی برای این‌که سرویس موقعیت باید زنده باشد یا نه.
 *
 * ردیابی فقط بین «شروع کار» و «پایان کار» (دکمهٔ صفحهٔ اصلی marketer_app → WebAppInterface) انجام
 * می‌شود؛ بیرون از ساعت کاری هیچ موقعیتی ثبت نمی‌شود. وضعیت شیفت سمت سرور (crm_api،
 * s_marketershifts) مرجع نهایی است — اگر سرور بگوید شیفت بسته است (مثلاً بستن خودکار نیمه‌شب)،
 * LocationService خودش stop() را صدا می‌زند.
 */
object DutyState {
    private const val TAG = "DutyState"
    private const val PREFS = "app_prefs"
    private const val KEY_ON_DUTY = "ON_DUTY"

    fun isOnDuty(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ON_DUTY, false)

    fun hasCredentials(context: Context): Boolean {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return p.getString("USER_ID", null) != null && p.getString("BEARER_TOKEN", null) != null
    }

    fun start(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ON_DUTY, true).apply()
        ensureRunning(context)
    }

    /** اگر در حال کار است و کاربر لاگین است، سرویس را (دوباره) استارت می‌کند. */
    fun ensureRunning(context: Context) {
        if (!isOnDuty(context) || !hasCredentials(context)) return
        val intent = Intent(context, LocationService::class.java)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
            else context.startService(intent)
            LocationWatchdogWorker.schedule(context)
        } catch (e: Exception) {
            // اندروید ۱۲+ استارت فورگراند سرویس از پس‌زمینه را در بعضی حالت‌ها رد می‌کند؛
            // watchdog یا باز شدن بعدی اپ دوباره تلاش می‌کند.
            Log.e(TAG, "استارت سرویس موقعیت ممکن نشد", e)
        }
    }

    fun stop(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ON_DUTY, false).apply()
        context.stopService(Intent(context, LocationService::class.java))
        LocationWatchdogWorker.cancel(context)
    }
}
