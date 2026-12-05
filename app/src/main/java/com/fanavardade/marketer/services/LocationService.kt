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
import com.fanavardade.marketer.utils.MockLocationDetector
import org.json.JSONObject

/**
 * ردیابی موقعیت بازاریاب — فقط در ساعت کاری (بین «شروع کار» و «پایان کار»، DutyState).
 *
 * دو جریان به سرور (crm_api از طریق Gateway، با JWT خودِ بازاریاب):
 *  1. موقعیت (marketer/new-location-for-tracking) — روش ارسال را هر شرکت از نقشهٔ زنده تعیین می‌کند
 *     و سرور در هر پاسخ برمی‌گرداند (کلید tracking): «distance» = با هر N متر جابه‌جایی،
 *     «interval» = هر N دقیقه یک‌بار (آخرین موقعیت تازه، حتی بدون جابه‌جایی).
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
        private const val MOCK_ALERT_ID = 4
        private const val CHANNEL_SERVICE = "location_service_channel"
        private const val CHANNEL_ALERT = "gps_alert_channel"

        private const val MIN_UPDATE_MS = 15_000L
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
    private var lastFix: Location? = null
    private var lastMockAppsSent: String? = null

    // روش ارسال (از سرور، کلید tracking) — پیش‌فرض‌ها همان پیش‌فرض سرور
    private fun trackMode() = sharedPreferences.getString("TRACK_MODE", "distance") ?: "distance"
    private fun trackDistance() = sharedPreferences.getInt("TRACK_DISTANCE_M", 15).coerceAtLeast(5)
    private fun trackIntervalMs() = sharedPreferences.getInt("TRACK_INTERVAL_MIN", 5).coerceAtLeast(1) * 60_000L

    /** حالت زمانی: حتی اگر GPS به‌خاطر ثابت‌ماندن آپدیت تازه ندهد، سر موعد آخرین موقعیت تازه ارسال شود */
    private val intervalRunnable = object : Runnable {
        override fun run() {
            if (trackMode() == "interval") {
                val fix = lastFix
                val fresh = lastFixElapsedMs > 0 && SystemClock.elapsedRealtime() - lastFixElapsedMs < 2 * 60_000L
                if (fix != null && fresh && System.currentTimeMillis() - lastSentAtMs >= trackIntervalMs() - 5_000) {
                    lastSent = fix
                    lastSentAtMs = System.currentTimeMillis()
                    sendLocationToServer(fix, MockLocationDetector.isMock(fix))
                }
            }
            handler.postDelayed(this, 30_000L)
        }
    }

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
        handler.removeCallbacks(intervalRunnable)
        handler.postDelayed(intervalRunnable, 30_000L)
        return START_STICKY
    }

    private fun createChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_SERVICE, "ثبت موقعیت در ساعت کاری", NotificationManager.IMPORTANCE_LOW)
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ALERT, "هشدار GPS و موقعیت جعلی", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "وقتی در ساعت کاری GPS گوشی خاموش شود یا موقعیت جعلی تشخیص داده شود"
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
        val isMock = MockLocationDetector.isMock(location)
        if (isMock) {
            // موقعیت جعلی هرگز «سالم» حساب نمی‌شود؛ ولی یک‌بار با پرچم به سرور می‌رود تا مدیر ببیند
            showMockAlert(null)
            if (!mockFixReported) {
                mockFixReported = true
                sendLocationToServer(location, true)
            }
            return
        }
        if (location.hasAccuracy() && location.accuracy > MAX_ACCURACY_METERS) return
        lastFixElapsedMs = SystemClock.elapsedRealtime()
        lastFix = location

        val now = System.currentTimeMillis()
        val due = if (trackMode() == "interval") {
            now - lastSentAtMs >= trackIntervalMs()
        } else {
            lastSent?.distanceTo(location)?.let { it >= trackDistance() } ?: true
        }
        if (due) {
            lastSent = location
            lastSentAtMs = now
            sendLocationToServer(location, false)
        }
    }

    private var mockFixReported = false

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

    /** هشدار به خودِ بازاریاب: موقعیت جعلی/برنامهٔ Fake GPS — به مدیر هم اطلاع داده می‌شود */
    private fun showMockAlert(appNames: String?) {
        val text = if (appNames.isNullOrBlank())
            "موقعیت ارسالی گوشی جعلی است. برنامهٔ تغییر موقعیت (Fake GPS) را خاموش و حذف کنید؛ این مورد به مدیر گزارش شد."
        else
            "برنامهٔ تغییر موقعیت روی گوشی نصب است: $appNames. آن را حذف کنید؛ این مورد به مدیر گزارش شد."
        val n = NotificationCompat.Builder(this, CHANNEL_ALERT)
            .setContentTitle("موقعیت جعلی تشخیص داده شد")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setSmallIcon(R.mipmap.ic_launcher)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setContentIntent(openAppIntent())
            .build()
        getSystemService(NotificationManager::class.java).notify(MOCK_ALERT_ID, n)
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

        val mockApps = MockLocationDetector.installedMockApps(this)
        if (mockApps.isNotEmpty()) {
            val serialized = MockLocationDetector.serialize(mockApps)
            data["mockapps"] = serialized
            if (serialized != lastMockAppsSent) {
                lastMockAppsSent = serialized
                showMockAlert(mockApps.joinToString("، ") { it.label })
            }
        } else if (lastMockAppsSent != null) {
            lastMockAppsSent = null
            cancelAlert(MOCK_ALERT_ID)
        }

        ApiConnection.post(this, "marketer/shift-heartbeat", data, token) { code, body -> handleServerReply(code, body) }
    }

    private fun sendLocationToServer(location: Location, isMock: Boolean) {
        val token = token() ?: return
        // fk_user سمت سرور از خودِ JWT خوانده می‌شود (نه از بدنهٔ درخواست)
        val data = mapOf(
            "lat" to location.latitude.toString(),
            "lon" to location.longitude.toString(),
            "ismock" to if (isMock) "1" else "0"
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
            json.optJSONObject("tracking")?.let { t ->
                sharedPreferences.edit()
                    .putString("TRACK_MODE", t.optString("mode", "distance"))
                    .putInt("TRACK_DISTANCE_M", t.optInt("distancemeters", 15))
                    .putInt("TRACK_INTERVAL_MIN", t.optInt("intervalminutes", 5))
                    .apply()
            }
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
        handler.removeCallbacks(intervalRunnable)
        cancelAlert(GPS_ALERT_ID)
        cancelAlert(MOCK_ALERT_ID)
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
