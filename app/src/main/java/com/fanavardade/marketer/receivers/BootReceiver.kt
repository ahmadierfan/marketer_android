package com.fanavardade.marketer.receivers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.fanavardade.marketer.utils.DutyState

/**
 * بعد از روشن‌شدن گوشی (یا آپدیت خودِ اپ)، اگه بازاریاب «در حال کار» بوده (دکمهٔ شروع کار
 * را زده و هنوز پایان کار نزده)، دوباره LocationService رو استارت می‌کنه — بدون اینکه لازم
 * باشه کاربر دستی اپ رو باز کنه. بیرون از ساعت کاری کاری نمی‌کند.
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

        if (!DutyState.isOnDuty(context) || !DutyState.hasCredentials(context)) {
            Log.d(TAG, "در حال کار نیست یا لاگین نیست، سرویس استارت نمی‌شه")
            return
        }

        Log.d(TAG, "action=${intent.action} دریافت شد، دوباره استارت LocationService")
        DutyState.ensureRunning(context)
    }
}
