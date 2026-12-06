package com.fanavardade.marketer

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.RelativeLayout
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.fanavardade.marketer.utils.OemAutostartHelper
import com.fanavardade.marketer.utils.DutyState
import android.webkit.CookieManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider


class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var loadingLayout: RelativeLayout
    private lateinit var fileChooserLauncher: ActivityResultLauncher<Intent>
    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null
    private var cameraImageUri: Uri? = null
    private var backPressedTime: Long = 0
    private lateinit var backCallback: OnBackPressedCallback
    private lateinit var toast: Toast

    /**
     * اجازهٔ موقعیت دو مرحله‌ای (الزام اندروید ۱۰+): اول «هنگام استفاده»، بعد با توضیح، «همیشه»
     * — بدون دومی، وقتی اپ بسته است موقعیتی ثبت نمی‌شود و مدیر هشدار قطع GPS می‌گیرد.
     * از onCreate و از دکمهٔ «دادن اجازه» در marketer_app (WebAppInterface) صدا زده می‌شود.
     */
    // ---------------------------------------------------------------- آماده‌سازی گوشی
    // یک‌بار بعد از نصب (و هر بار اپ باز شود تا وقتی کامل نشده) به‌ترتیب و یکی‌یکی:
    //   ۱. اجازهٔ اعلان (اندروید ۱۳+) — هشدار GPS خاموش/موقعیت جعلی به خودِ بازاریاب
    //   ۲. اجازهٔ موقعیت دقیق  ۳. «همیشه مجاز» (پس‌زمینه)  ۴. روشن بودن GPS
    //   ۵. معافیت از بهینه‌سازی باتری  ۶. راهنمای Autostart سازندهٔ گوشی (فقط یک‌بار)
    // هر مرحله در هر اجرای اپ حداکثر یک‌بار پرسیده می‌شود (askedThisLaunch) تا کاربر در حلقه گیر نکند؛
    // صفحهٔ اصلی marketer_app هم چک‌لیست موارد ناقص را با دکمهٔ رفع نشان می‌دهد و «شروع کار» را تا
    // کامل‌شدن موارد ضروری نمی‌گذارد.
    private val askedThisLaunch = mutableSetOf<String>()

    fun runSetupWizard() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && "notif" !in askedThisLaunch &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            askedThisLaunch += "notif"
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 101)
            return
        }
        if ("fine" !in askedThisLaunch && !hasFineLocation()) {
            askedThisLaunch += "fine"
            requestPermissions(
                arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION),
                102
            )
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && hasFineLocation() && "background" !in askedThisLaunch &&
            checkSelfPermission(android.Manifest.permission.ACCESS_BACKGROUND_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            askedThisLaunch += "background"
            requestBackgroundLocationIfNeeded()
            return
        }
        if ("gps" !in askedThisLaunch && !isGpsOn()) {
            askedThisLaunch += "gps"
            AlertDialog.Builder(this)
                .setTitle("روشن کردن GPS")
                .setMessage("برای ثبت مسیر در ساعت کاری، موقعیت مکانی (GPS) گوشی باید روشن باشد.")
                .setPositiveButton("روشن کردن") { _, _ ->
                    startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                }
                .setNegativeButton("بعداً") { _, _ -> runSetupWizard() }
                .setCancelable(false)
                .show()
            return
        }
        if ("battery" !in askedThisLaunch) {
            askedThisLaunch += "battery"
            checkAndRequestBatteryOptimizationExemption() // خودش بعدش راهنمای Autostart را یک‌بار نشان می‌دهد
        }
    }

    private fun isGpsOn(): Boolean = try {
        (getSystemService(Context.LOCATION_SERVICE) as android.location.LocationManager)
            .isProviderEnabled(android.location.LocationManager.GPS_PROVIDER)
    } catch (e: Exception) {
        false
    }

    fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 101)
        }
    }

    /** وقتی کاربر یک بار «رد» زده، اندروید دیگر پنجره نشان نمی‌دهد — تنها راه، صفحهٔ تنظیمات خودِ اپ است */
    fun openAppSettings() {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).setData(Uri.parse("package:$packageName")))
    }

    fun openAutostartSettings(): Boolean {
        val intent = OemAutostartHelper.getAutostartIntent(this) ?: return false
        return try {
            startActivity(intent)
            getSharedPreferences("app_prefs", Context.MODE_PRIVATE).edit().putBoolean("oem_autostart_prompt_shown", true).apply()
            true
        } catch (e: Exception) {
            false
        }
    }

    override fun onResume() {
        super.onResume()
        // برگشت از تنظیمات (GPS/اجازه/باتری): صفحهٔ وب چک‌لیست را تازه کند
        if (::webView.isInitialized) {
            webView.evaluateJavascript("window.dispatchEvent(new Event('native-resume'))", null)
        }
    }

    fun requestLocationPermissions() {
        val prefs = getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
        if (checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            // قبلاً پرسیده شده و «دیگر نپرس» خورده → پنجرهٔ سیستمی دیگر باز نمی‌شود، فقط تنظیمات اپ
            if (prefs.getBoolean("fine_requested", false) &&
                !shouldShowRequestPermissionRationale(android.Manifest.permission.ACCESS_FINE_LOCATION)) {
                openAppSettings()
                return
            }
            prefs.edit().putBoolean("fine_requested", true).apply()
            requestPermissions(
                arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION),
                102
            )
            return
        }
        requestBackgroundLocationIfNeeded()
    }

    private fun requestBackgroundLocationIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        if (checkSelfPermission(android.Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED) return
        AlertDialog.Builder(this)
            .setTitle("ثبت موقعیت وقتی اپ بسته است")
            .setMessage("برای این‌که مسیر شما در ساعت کاری حتی با بستن اپ ثبت شود، در صفحهٔ بعد گزینهٔ «همیشه مجاز» (Allow all the time) را انتخاب کنید. بیرون از ساعت کاری (بعد از «پایان کار») هیچ موقعیتی ثبت نمی‌شود.")
            .setPositiveButton("باشه") { _, _ ->
                requestPermissions(arrayOf(android.Manifest.permission.ACCESS_BACKGROUND_LOCATION), 105)
            }
            .setNegativeButton("بعداً") { _, _ -> runSetupWizard() }
            .show()
    }

    /**
     * بدون معافیت از بهینه‌سازی باتری، اندروید (به‌خصوص Doze) می‌تونه اتصال شبکهٔ
     * LocationService رو در حالت idle طولانی محدود کنه. این متد وضعیت رو چک
     * می‌کنه و اگه معاف نیست، بعد از یک توضیح کوتاه، دیالوگ سیستمی رو باز می‌کنه.
     */
    fun checkAndRequestBatteryOptimizationExemption() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            checkAndShowOemAutostartGuide()
            return
        }

        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (powerManager.isIgnoringBatteryOptimizations(packageName)) {
            checkAndShowOemAutostartGuide()
            return
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle("ردیابی مطمئن موقعیت")
            .setMessage("برای اینکه موقعیت شما حتی وقتی اپ باز نیست با تأخیر یا قطعی ثبت نشه، لازمه این اپ از بهینه‌سازی باتری اندروید معاف بشه. در صفحهٔ بعد گزینهٔ «Allow»/«اجازه» رو انتخاب کنید.")
            .setPositiveButton("باشه") { _, _ ->
                try {
                    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                    intent.data = Uri.parse("package:$packageName")
                    startActivity(intent)
                } catch (e: Exception) {
                    Log.e("Main", "خطا در باز کردن تنظیمات بهینه‌سازی باتری", e)
                }
            }
            .setNegativeButton("بعداً") { d, _ -> d.dismiss() }
            .setCancelable(true)
            .create()
        dialog.setOnDismissListener { checkAndShowOemAutostartGuide() }
        dialog.show()
    }

    /**
     * روی OEMهایی مثل شیائومی/هواوی/اوپو/ویوو که تنظیم اختصاصی خودشون رو دارن،
     * فقط یک‌بار برای همیشه (نه هر بار لاگین/باز شدن اپ) یک راهنمای کوتاه با لینک
     * مستقیم به همون صفحه نشون می‌ده. هیچ API عمومی برای چک‌کردن وضعیت فعلی این
     * تنظیم وجود نداره، پس فقط بر اساس یک فلگ محلی جلوی نمایش تکراری رو می‌گیریم.
     */
    private fun checkAndShowOemAutostartGuide() {
        val sharedPreferences = getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
        if (sharedPreferences.getBoolean("oem_autostart_prompt_shown", false)) return

        val autostartIntent = OemAutostartHelper.getAutostartIntent(this) ?: return

        sharedPreferences.edit().putBoolean("oem_autostart_prompt_shown", true).apply()

        AlertDialog.Builder(this)
            .setTitle("یک تنظیم مهم دیگه برای گوشی شما")
            .setMessage("گوشی‌های ${Build.MANUFACTURER} علاوه بر تنظیمات استاندارد اندروید، یک محدودیت اختصاصی خودشون دارن که ممکنه ثبت موقعیت رو با تأخیر یا قطعی مواجه کنه. لطفاً توی صفحهٔ بعد، اجازهٔ «Autostart»/«اجرای خودکار» یا «حفاظت» رو برای این اپ فعال کنید.")
            .setPositiveButton("باز کردن تنظیمات") { _, _ ->
                try {
                    startActivity(autostartIntent)
                } catch (e: Exception) {
                    Log.e("Main", "خطا در باز کردن تنظیمات OEM", e)
                }
            }
            .setNegativeButton("بعداً") { d, _ -> d.dismiss() }
            .setCancelable(true)
            .show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // برای نمایش تمام صفحه
        window.decorView.systemUiVisibility = (
                android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                        android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                )
        setContentView(R.layout.activity_main)


        backCallback = object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (backPressedTime + 2000 > System.currentTimeMillis()) {
                    toast.cancel()
                    finish() // بستن برنامه
                } else {
                    toast = Toast.makeText(
                        this@MainActivity,
                        "برای خروج دوبار دکمه بازگشت را بزنید",
                        Toast.LENGTH_SHORT
                    )
                    toast.show()
                    backPressedTime = System.currentTimeMillis()
                }
            }
        }

        // اضافه کردن callback به dispatcher با رعایت lifecycle
        onBackPressedDispatcher.addCallback(this, backCallback)

        // بررسی دسترسی ها
        // ردیابی فقط در ساعت کاری — اگر «شروع کار» زده شده و اپ دوباره باز شده، ادامه بده
        DutyState.ensureRunning(this)

        fileChooserLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) {
                val data = result.data
                val resultUri = data?.data
                val results = resultUri?.let { arrayOf(it) }
                fileChooserCallback?.onReceiveValue(results)
            } else {
                fileChooserCallback?.onReceiveValue(null)
            }
            fileChooserCallback = null
        }

        setupWebView()
        requestHomeShortcutOnce()
        runSetupWizard()
    }

    /**
     * لانچرهای بدون کشوی برنامه (مثل Go/MIUI روی گوشی‌های شیائومی) اپی را که خارج از Play Store نصب
     * شده (APK/adb) خودشان روی صفحهٔ اصلی نمی‌گذارند و اپ عملاً پیدا نمی‌شود. اولین بار که اپ باز
     * می‌شود از لانچر می‌خواهیم میانبرش را روی صفحهٔ اصلی بگذارد (لانچر خودش تأیید می‌گیرد). یک‌بار.
     */
    private fun requestHomeShortcutOnce() {
        val prefs = getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
        if (prefs.getBoolean("home_shortcut_requested", false)) return
        prefs.edit().putBoolean("home_shortcut_requested", true).apply()
        try {
            if (!androidx.core.content.pm.ShortcutManagerCompat.isRequestPinShortcutSupported(this)) return
            val launch = Intent(this, SplashActivity::class.java).setAction(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
            val shortcut = androidx.core.content.pm.ShortcutInfoCompat.Builder(this, "marketer_home")
                .setShortLabel(getString(R.string.app_name))
                .setIcon(androidx.core.graphics.drawable.IconCompat.createWithResource(this, R.mipmap.ic_launcher))
                .setIntent(launch)
                .build()
            androidx.core.content.pm.ShortcutManagerCompat.requestPinShortcut(this, shortcut, null)
        } catch (e: Exception) {
            Log.w("MainActivity", "home shortcut request failed", e)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        // هر نتیجه (قبول یا رد) → مرحلهٔ بعدی آماده‌سازی؛ بعد از چرخهٔ فعلی تا پیام‌های رد اول دیده شوند
        if (requestCode in listOf(101, 102, 105)) {
            window.decorView.post { runSetupWizard() }
            if (::webView.isInitialized) webView.evaluateJavascript("window.dispatchEvent(new Event('native-resume'))", null)
        }
        when (requestCode) {
            101 -> { // دسترسی اطلاع‌رسانی
                if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                    Log.d("Main", "Notification permission granted")
                } else {
                    Log.e("Main", "Notification permission denied")
                    showPermissionDeniedMessage("اجازه اطلاع رسانی لازم است.")
                }
            }
            102 -> { // دسترسی موقعیت مکانی
                if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                    DutyState.ensureRunning(this)
                } else {
                    Log.e("Main", "Location permission denied")
                    showPermissionDeniedMessage("اجازه دسترسی به موقعیت لازم است.")
                }
            }
            105 -> { // «همیشه مجاز»
                if (grantResults.isEmpty() || grantResults[0] != PackageManager.PERMISSION_GRANTED) {
                    showPermissionDeniedMessage("بدون «همیشه مجاز»، وقتی اپ بسته است موقعیت ثبت نمی‌شود.")
                }
            }
            103 -> {
                if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                    //Toast.makeText(this, "دسترسی دوربین داده شد", Toast.LENGTH_SHORT).show()
                } else {
                    //Toast.makeText(this, "دسترسی دوربین رد شد", Toast.LENGTH_SHORT).show()
                }
            }
            104 -> {
                if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                    //Toast.makeText(this, "دسترسی میکروفن داده شد", Toast.LENGTH_SHORT).show()
                } else {
                    //Toast.makeText(this, "دسترسی میکروفن رد شد", Toast.LENGTH_SHORT).show()
                }
            }

        }
    }

    private fun createImageFile(): java.io.File? {
        return try {
            val timeStamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss").format(java.util.Date())
            val imageFileName = "JPEG_${timeStamp}_"
            val storageDir = cacheDir
            java.io.File.createTempFile(imageFileName, ".jpg", storageDir)
        } catch (ex: Exception) {
            Log.e("Main", "خطا در ساخت فایل تصویر", ex)
            null
        }
    }


    private fun setupWebView() {
        webView = findViewById(R.id.webView)
        loadingLayout = findViewById(R.id.loadingLayout)

        val webSettings: WebSettings = webView.settings
        webSettings.javaScriptEnabled = true
        webSettings.domStorageEnabled = true
        webSettings.setSupportZoom(true)
        webSettings.builtInZoomControls = true
        webSettings.displayZoomControls = false
        webSettings.useWideViewPort = true
        webSettings.loadWithOverviewMode = true
        webSettings.cacheMode = WebSettings.LOAD_DEFAULT
        webSettings.setGeolocationEnabled(true)

        webView.addJavascriptInterface(WebAppInterface(this), "AndroidApp")

        // فعال کردن مدیریت کوکی
        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(webView, true) // برای API 21 به بالا

        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                super.onPageFinished(view, url)
                loadingLayout.visibility = RelativeLayout.GONE
                webView.visibility = WebView.VISIBLE
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url?.toString() ?: return false

                if (url.startsWith("geo:") || url.contains("maps.google.com")) {
                    val context = view?.context
                    if (context != null) {
                        try {
                            val uri = Uri.parse(url)
                            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            val chooser = Intent.createChooser(intent, "انتخاب مسیریاب")
                            context.startActivity(chooser)
                        } catch (e: ActivityNotFoundException) {
                            Toast.makeText(context, "هیچ اپلیکیشن مسیریابی نصب نشده است", Toast.LENGTH_SHORT).show()
                        } catch (e: Exception) {
                            e.printStackTrace()
                            Toast.makeText(context, "خطا در باز کردن لینک نقشه", Toast.LENGTH_SHORT).show()
                        }
                    } else {
                        Log.e("WebView", "View یا Context null است")
                    }
                    return true
                }
                if (url.startsWith("tel:")) {
                    try {
                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                        val chooser = Intent.createChooser(intent, "Open with")
                        view?.context?.startActivity(chooser)
                        return true
                    } catch (e: Exception) {
                        e.printStackTrace()
                        Toast.makeText(view?.context, "خطا در باز کردن شماره تلفن", Toast.LENGTH_SHORT).show()
                    }
                    return true
                }
                return false
            }
        }

        fileChooserLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) {
                val results: Array<Uri>? = when {
                    result.data == null && cameraImageUri != null -> arrayOf(cameraImageUri!!)
                    result.data?.data != null -> arrayOf(result.data!!.data!!)
                    else -> null
                }
                fileChooserCallback?.onReceiveValue(results)
            } else {
                fileChooserCallback?.onReceiveValue(null)
            }
            fileChooserCallback = null
        }
        webView.webChromeClient = object : WebChromeClient() {
            // navigator.geolocation در marketer_app (موقعیت لحظهٔ شروع/پایان کار) — اجازهٔ واقعی
            // همان اجازهٔ موقعیت خود اپ است
            override fun onGeolocationPermissionsShowPrompt(
                origin: String?,
                callback: android.webkit.GeolocationPermissions.Callback?
            ) {
                callback?.invoke(origin, hasFineLocation(), false)
            }

            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>,
                fileChooserParams: FileChooserParams
            ): Boolean {
                fileChooserCallback?.onReceiveValue(null)
                fileChooserCallback = filePathCallback

                val contentSelectionIntent = Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                }

                val intentArray: Array<Intent> = if (
                    ContextCompat.checkSelfPermission(this@MainActivity, android.Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                ) {
                    val takePictureIntent = Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE)
                    val file = createImageFile()
                    if (file != null && takePictureIntent.resolveActivity(packageManager) != null) {
                        cameraImageUri = FileProvider.getUriForFile(
                            this@MainActivity,
                            "$packageName.fileprovider",
                            file
                        )
                        takePictureIntent.putExtra(android.provider.MediaStore.EXTRA_OUTPUT, cameraImageUri)
                        arrayOf(takePictureIntent)
                    } else {
                        arrayOf()
                    }
                } else {
                    arrayOf()
                }

                val chooserIntent = Intent(Intent.ACTION_CHOOSER).apply {
                    putExtra(Intent.EXTRA_INTENT, contentSelectionIntent)
                    putExtra(Intent.EXTRA_TITLE, "انتخاب فایل")
                    putExtra(Intent.EXTRA_INITIAL_INTENTS, intentArray)
                }

                fileChooserLauncher.launch(chooserIntent)
                return true
            }


        }


        val webViewUrl: String = getString(R.string.webview_base_url)
        webView.loadUrl(webViewUrl)
    }

    private fun hasFineLocation() =
        checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun showPermissionDeniedMessage(message: String) {
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show()
    }

    // برای تبدیل صدا به متن

    private val SPEECH_REQUEST_CODE = 200

    fun startSpeechInput() {
        val intent = Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        intent.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        intent.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, "fa-IR")
        intent.putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, "لطفاً صحبت کنید...")
        try {
            startActivityForResult(intent, SPEECH_REQUEST_CODE)
        } catch (e: Exception) {
            Toast.makeText(this, "امکان دسترسی به تشخیص صدا وجود ندارد", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == SPEECH_REQUEST_CODE && resultCode == RESULT_OK && data != null) {
            val result = data.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)
            val recognizedText = result?.get(0) ?: ""
            webView.post {
                webView.evaluateJavascript("window.onSpeechResult('${recognizedText}');", null)
            }
        }
    }

}
