package com.fanavardade.marketer.utils

import android.app.AppOpsManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.location.Location
import android.os.Build

/**
 * تشخیص موقعیت جعلی (Fake GPS):
 *  1. هر Location خودش پرچم mock دارد (اندروید ۱۲+: isMock، قبل از آن isFromMockProvider) —
 *     قطعی‌ترین نشانه: یعنی همین موقعیت را یک برنامهٔ دیگر جعل کرده.
 *  2. برنامه‌هایی که مجوز ACCESS_MOCK_LOCATION خواسته‌اند (عملاً فقط برنامه‌های تغییر موقعیت) و
 *     آن که در «تنظیمات توسعه‌دهنده ← انتخاب برنامهٔ مکان جعلی» انتخاب شده (AppOps مجاز = در حال استفاده).
 * فهرست برنامه‌ها به QUERY_ALL_PACKAGES نیاز دارد (Manifest) — چون اپ از Play Store نصب نمی‌شود مشکلی نیست.
 */
object MockLocationDetector {

    private const val MOCK_PERMISSION = "android.permission.ACCESS_MOCK_LOCATION"

    @Suppress("DEPRECATION")
    fun isMock(location: Location): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) location.isMock else location.isFromMockProvider

    data class MockApp(val label: String, val packageName: String, val active: Boolean)

    @Suppress("DEPRECATION")
    fun installedMockApps(context: Context): List<MockApp> {
        val pm = context.packageManager
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager
        val packages = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
                pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong()))
            else pm.getInstalledPackages(PackageManager.GET_PERMISSIONS)
        } catch (e: Exception) {
            return emptyList()
        }

        val result = mutableListOf<MockApp>()
        for (p in packages) {
            if (p.packageName == context.packageName) continue
            val app = p.applicationInfo ?: continue
            if (app.flags and ApplicationInfo.FLAG_SYSTEM != 0) continue
            if (p.requestedPermissions?.contains(MOCK_PERMISSION) != true) continue

            val active = try {
                appOps?.let {
                    val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                        it.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_MOCK_LOCATION, app.uid, p.packageName)
                    else it.checkOpNoThrow(AppOpsManager.OPSTR_MOCK_LOCATION, app.uid, p.packageName)
                    mode == AppOpsManager.MODE_ALLOWED
                } ?: false
            } catch (e: Exception) {
                false
            }
            val label = try { pm.getApplicationLabel(app).toString() } catch (e: Exception) { p.packageName }
            result += MockApp(label, p.packageName, active)
        }
        return result
    }

    /** قالب ارسال به سرور: نام‌ها با «|»، برنامهٔ در حال استفاده با «*» اول نام */
    fun serialize(apps: List<MockApp>): String =
        apps.joinToString("|") { (if (it.active) "*" else "") + it.label.replace("|", " ") }
}
