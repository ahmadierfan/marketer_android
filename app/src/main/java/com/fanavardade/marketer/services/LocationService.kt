package com.fanavardade.marketer.services

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import com.fanavardade.marketer.MainActivity
import com.fanavardade.marketer.R
import com.fanavardade.marketer.network.ApiConnection
import com.fanavardade.marketer.utils.DutyState
import org.json.JSONObject

/**
 * ردیابی موقعیت بازاریاب — فقط در ساعت کاری (بین «شروع کار» و «پایان کار»، DutyState).
 *
 * دو جریان به سرور (crm_api از طریق Gateway، با JWT خودِ بازاریاب):
 *  1. موقعیت (marketer/new-location-for-tracking): با جابه‌جایی > ۱۵ متر، یا حداقل هر ۵ دقیقه
 *     وقتی موقعیت تازه هست (برای این‌که مسیر بازاریابِ ساکن در یک مغازه هم خالی نماند).
 *  2. heartbeat (marketer/shift-heartbeat) هر ۲ دقیقه + فوراً با خاموش/روشن شدن GPS:
 *     «GPS روشن است؟ آخرین موقعیت چند ثانیه پیش بود؟ باتری؟». سرور با همین تشخیص می‌دهد
 *     قطعی از GPS خاموش است، از نبودِ سیگنال، یا گوشی کلاً قطع است (وقتی heartbeat هم نمی‌رسد).
 *
 * خاموش‌شدن GPS در ساعت کاری: فوراً یک نوتیفیکیشن پرصدا به خودِ بازاریاب (با دکمهٔ روشن‌کردن)؛
 * اگر تا چند دقیقه (تنظیم شرکت) روشن نشد، سرور به مدیر هشدار می‌دهد.
 */
class LocationService : Service(), LocationListener {

    companion object {
        private const val TAG = "LocationService"
        private const val FOREGROUND_ID = 1
        private const val GPS_ALERT_ID = 2
        private const val LOGIN_ALERT_ID = 3
        private const val CHANNEL_SERVICE = "location_service_channel"
        private const val CHANNEL_ALERT = "gps_alert_channel"

        private const val MIN_UPDATE_MS = 15_000L
        private const val MIN_MOVE_METERS = 15f
        private const val MAX_SILENCE_MS = 5 * 60_000L
        private const val HEARTBEAT_MS = 2 * 60_000L
        private const val MAX_ACCURACY_METERS = 200f
    }

    private lateinit var locationManager: LocationManager
    private lateinit var sharedPreferences: SharedPreferences
    private val handler = Handler(Looper.getMainLooper())

    private var lastSent: Location? = null
    private var lastSentAtMs: Long = 0
    private var lastFixElapsedMs: Long = 0
    private var updatesRequested = false

    private val heartbeatRunnable = object : Runnable {
        override fun run() {
            sendHeartbeat()
            handler.postDelayed(this, HEARTBEAT_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        sharedPreferences = getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        createChannels()
        startForegroundCompat()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!DutyState.isOnDuty(this) || !DutyState.hasCredentials(this)) {
            Log.d(TAG, "در حال کار نیست — سرویس متوقف می‌شود")
            stopSelf()
            return START_NOT_STICKY
        }
        startLocationUpdates()
        handler.removeCallbacks(heartbeatRunnable)
        handler.post(heartbeatRunnable)
        return START_STICKY
    }

    private fun createChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_SERVICE, "ثبت موقعیت در ساعت کاری", NotificationManager.IMPORTANCE_LOW)
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ALERT, "هشدار خاموش بودن GPS", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "وقتی در ساعت کاری GPS گوشی خاموش شود"
                enableVibration(true)
            }
        )
    }

    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun startForegroundCompat() {
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_SERVICE)
            .setContentTitle("در حال کار")
            .setContentText("موقعیت شما تا «پایان کار» ثبت می‌شود")
            .setSmallIcon(R.mipmap.ic_launcher)
            .setOngoing(true)
            .setContentIntent(openAppIntent())
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(FOREGROUND_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } else {
            startForeground(FOREGROUND_ID, notification)
        }
    }

    private fun hasLocationPermission() =
        checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun isGpsEnabled() = try {
        locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)
    } catch (e: Exception) {
        false
    }

    @SuppressLint("MissingPermission")
    private fun startLocationUpdates() {
        if (updatesRequested) return
        if (!hasLocationPermission()) {
            Log.e(TAG, "مجوز موقعیت‌یابی صادر نشده است")
            return
        }
        // GPS اصلی است؛ شبکه (Wi-Fi/دکل) فقط پشتیبان داخل ساختمان با دقت محدود
        for (provider in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            try {
                if (locationManager.allProviders.contains(provider)) {
                    locationManager.requestLocationUpdates(provider, MIN_UPDATE_MS, 0f, this, Looper.getMainLooper())
                }
            } catch (e: Exception) {
                Log.e(TAG, "requestLocationUpdates($provider) شکست خورد", e)
            }
        }
        updatesRequested = true
        if (!isGpsEnabled()) showGpsOffAlert()
    }

    override fun onLocationChanged(location: Location) {
        if (location.hasAccuracy() && location.accuracy > MAX_ACCURACY_METERS) return
        lastFixElapsedMs = SystemClock.elapsedRealtime()

        val now = System.currentTimeMillis()
        val moved = lastSent?.distanceTo(location)?.let { it > MIN_MOVE_METERS } ?: true
        if (moved || now - lastSentAtMs >= MAX_SILENCE_MS) {
            lastSent = location
            lastSentAtMs = now
            sendLocationToServer(location)
        }
    }

    // در API های قدیمی این سه متد abstract هستند
    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}

    override fun onProviderDisabled(provider: String) {
        if (provider == LocationManager.GPS_PROVIDER) {
            Log.d(TAG, "GPS خاموش شد")
            showGpsOffAlert()
            sendHeartbeat()
        }
    }

    override fun onProviderEnabled(provider: String) {
        if (provider == LocationManager.GPS_PROVIDER) {
            Log.d(TAG, "GPS روشن شد")
            cancelAlert(GPS_ALERT_ID)
            sendHeartbeat()
        }
    }

    private fun showGpsOffAlert() {
        val settings = PendingIntent.getActivity(
            this, 1, Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = NotificationCompat.Builder(this, CHANNEL_ALERT)
            .setContentTitle("GPS گوشی خاموش است")
            .setContentText("شما در ساعت کاری هستید؛ GPS را روشن کنید، وگرنه به مدیر اطلاع داده می‌شود.")
            .setStyle(NotificationCompat.BigTextStyle().bigText("شما در ساعت کاری هستید؛ GPS (موقعیت مکانی) را روشن کنید، وگرنه بعد از چند دقیقه به مدیر اطلاع داده می‌شود."))
            .setSmallIcon(R.mipmap.ic_launcher)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setOngoing(true)
            .setContentIntent(settings)
            .addAction(0, "روشن کردن GPS", settings)
            .build()
        getSystemService(NotificationManager::class.java).notify(GPS_ALERT_ID, n)
    }

    private fun showLoginAlert() {
        val n = NotificationCompat.Builder(this, CHANNEL_ALERT)
            .setContentTitle("دوباره وارد اپ شوید")
            .setContentText("نشست شما منقضی شده و موقعیت ثبت نمی‌شود.")
            .setSmallIcon(R.mipmap.ic_launcher)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openAppIntent())
            .build()
        getSystemService(NotificationManager::class.java).notify(LOGIN_ALERT_ID, n)
    }

    private fun cancelAlert(id: Int) {
        getSystemService(NotificationManager::class.java).cancel(id)
    }

    private fun batteryPercent(): Int? = try {
        val status = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = status?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = status?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        if (level >= 0 && scale > 0) level * 100 / scale else null
    } catch (e: Exception) {
        null
    }

    private fun token(): String? = sharedPreferences.getString("BEARER_TOKEN", null)

    private fun sendHeartbeat() {
        val token = token() ?: return
        val gpsOn = hasLocationPermission() && isGpsEnabled()
        val fixAgeSec = if (lastFixElapsedMs > 0) (SystemClock.elapsedRealtime() - lastFixElapsedMs) / 1000 else null

        val data = mutableMapOf<String, String?>("gpsenabled" to if (gpsOn) "1" else "0")
        if (fixAgeSec != null) data["fixage"] = fixAgeSec.toString()
        batteryPercent()?.let { data["battery"] = it.toString() }

        ApiConnection.post(this, "marketer/shift-heartbeat", data, token) { code, body -> handleServerReply(code, body) }
    }

    private fun sendLocationToServer(location: Location) {
        val token = token() ?: return
        // fk_user سمت سرور از خودِ JWT خوانده می‌شود (نه از بدنهٔ درخواست)
        val data = mapOf(
            "lat" to location.latitude.toString(),
            "lon" to location.longitude.toString()
        )
        ApiConnection.post(this, "marketer/new-location-for-tracking", data, token) { code, body -> handleServerReply(code, body) }
    }

    /** سرور مرجع وضعیت شیفت است: onduty=false یعنی شیفت بسته شده → ردیابی متوقف شود. */
    private fun handleServerReply(code: Int, body: String?) {
        if (code == 401) {
            handler.post { showLoginAlert() }
            return
        }
        if (code !in 200..299 || body == null) return
        try {
            val json = JSONObject(body)
            if (json.has("onduty") && !json.optBoolean("onduty", true)) {
                Log.d(TAG, "سرور می‌گوید شیفت بسته است — توقف ردیابی")
                handler.post { DutyState.stop(applicationContext) }
            } else {
                handler.post { cancelAlert(LOGIN_ALERT_ID) }
            }
        } catch (e: Exception) {
            // پاسخ غیر JSON — نادیده
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * وقتی کاربر اپ را از Recents می‌کِشد، پیش‌فرض اندروید (بدون این override) این است که
     * سرویس هم متوقف شود. صراحتاً override می‌شود تا ردیابی در ساعت کاری ادامه پیدا کند —
     * هم‌راستا با android:stopWithTask="false" در Manifest.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        Log.d(TAG, "اپ از Recents حذف شد، سرویس موقعیت ادامه می‌دهد")
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacks(heartbeatRunnable)
        cancelAlert(GPS_ALERT_ID)
        if (updatesRequested) {
            try {
                locationManager.removeUpdates(this)
            } catch (e: Exception) {
                Log.e(TAG, "removeUpdates", e)
            }
        }
        Log.d(TAG, "سرویس متوقف شد")
    }
}
