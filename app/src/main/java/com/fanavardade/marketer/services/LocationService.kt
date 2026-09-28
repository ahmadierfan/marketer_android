package com.fanavardade.marketer.services

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.fanavardade.marketer.R
import com.fanavardade.marketer.network.ApiConnection

class LocationService : Service(), LocationListener {

    private lateinit var locationManager: LocationManager
    private var lastLocation: Location? = null
    private val locationUpdateInterval: Long = 10000 // 10 ثانیه
    private lateinit var sharedPreferences: SharedPreferences
    private var userId: String? = null
    private var bearerToken: String? = null

    override fun onCreate() {
        super.onCreate()
        Log.d("LocationService", "سرویس ایجاد شد")

        sharedPreferences = getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
        userId = sharedPreferences.getString("USER_ID", null)
        bearerToken = sharedPreferences.getString("BEARER_TOKEN", null)

        startForegroundService()

        startLocationUpdates()
    }

    private fun startForegroundService() {
        val channelId = "location_service_channel"
        val channelName = "Location Service"

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                channelName,
                NotificationManager.IMPORTANCE_LOW
            )
            val notificationManager = getSystemService(NotificationManager::class.java)
            notificationManager.createNotificationChannel(channel)
        }

        val notification: Notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("فعال")
            .setContentText("")
            .setSmallIcon(R.mipmap.ic_launcher)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } else {
            startForeground(1, notification)
        }
    }

    @SuppressLint("MissingPermission")
    private fun startLocationUpdates() {
        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            Log.d("LocationService", "درخواست دریافت موقعیت مکانی آغاز شد")

            // دریافت آخرین موقعیت شناخته‌شده
            val lastKnownLocation = locationManager.getLastKnownLocation(LocationManager.GPS_PROVIDER)
            if (lastKnownLocation != null) {
                sendLocationToServer(lastKnownLocation)
                lastLocation = lastKnownLocation
            }

            // درخواست برای آپدیت‌های جدید موقعیت مکانی
            locationManager.requestLocationUpdates(
                LocationManager.GPS_PROVIDER,
                locationUpdateInterval,
                5f,
                this
            )
        } else {
            Log.e("LocationService", "مجوز موقعیت‌یابی صادر نشده است")
        }
    }

    override fun onLocationChanged(location: Location) {
        if (userId == null || bearerToken == null) {
            Log.e("LocationService", "USER_ID/BEARER_TOKEN مقدار ندارد، ارسال موقعیت متوقف شد")
            return
        }

        if (lastLocation == null || lastLocation!!.distanceTo(location) > 10) {
            lastLocation = location
            sendLocationToServer(location)
        }
    }

    private fun sendLocationToServer(location: Location) {
        val token = bearerToken
        if (token == null) {
            Log.e("LocationService", "BEARER_TOKEN مقدار ندارد، ارسال موقعیت متوقف شد")
            return
        }

        // fk_user سمت سرور از خودِ JWT خوانده می‌شود (نه از بدنهٔ درخواست) — طبق قرارداد امنیتی
        // این endpoint در crm_api (برخلاف نسخهٔ بدون-auth تکنسین در homeease_api).
        val data = mapOf(
            "lat" to location.latitude.toString(),
            "lon" to location.longitude.toString()
        )

        ApiConnection.sendData(this, "marketer/new-location-for-tracking", data, token) { success, response ->
            if (success) {
                Log.d("LocationService", "موقعیت ارسال شد: $response")
            } else {
                Log.e("LocationService", "خطا در ارسال موقعیت: $response")
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? {
        return null
    }

    /**
     * وقتی کاربر اپ را از Recents می‌کِشد، پیش‌فرض اندروید (بدون این override) این است که
     * سرویس هم متوقف شود. برخلاف homeease_android، این‌جا صراحتاً override می‌شود تا
     * ردیابی موقعیت واقعاً در پس‌زمینه ادامه پیدا کند — هم‌راستا با android:stopWithTask="false"
     * در Manifest.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        Log.d("LocationService", "اپ از Recents حذف شد، سرویس موقعیت ادامه می‌دهد")
    }

    override fun onDestroy() {
        super.onDestroy()
        Log.d("LocationService", "سرویس متوقف شد")
        locationManager.removeUpdates(this)
    }
}
