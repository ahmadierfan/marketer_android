import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

// امضای release فقط از فایل محلی keystore.properties (هرگز در git): storeFile / storePassword / keyAlias / keyPassword.
// همان کلید برای همهٔ فروشگاه‌ها — به‌روزرسانی بعدی هر فروشگاه باید با همین کلید امضا شود؛ گم شدنش = انتشار نسخهٔ تازه ممکن نیست.
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "com.fanavardade.marketer"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.fanavardade.marketer"
        minSdk = 26
        targetSdk = 34
        // v2.0 (۱۷ آذر ۱۴۰۵): اپ سه‌سمتی مدیر/سرپرست/بازاریاب + انتشار در مایکت/بازار
        versionCode = 6
        versionName = "2.0.1"

        // آدرس‌ها هنگام بیلد قابل تعیین‌اند (بدون ویرایش سورس):
        //   ./gradlew assembleMyketRelease -PwebviewUrl=https://marketer.example.com -PapiBaseUrl=https://api.example.com/api/crm/v1/company/
        // پیش‌فرض: debug = آدرس امولاتور به marketer_app روی همین کامپیوتر؛ release = Production شهابان.
        val apiBaseUrl = (project.findProperty("apiBaseUrl") as String?) ?: "https://api.shahaban.com/api/crm/v1/company/"
        resValue("string", "api_base_url", apiBaseUrl)

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (keystoreProps.getProperty("storeFile") != null) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    // هر فروشگاه یک فلیور: فایل خروجی جدا، و تفاوت مجوزها (Google Play مجوز QUERY_ALL_PACKAGES را رد می‌کند).
    flavorDimensions += "store"
    productFlavors {
        create("myket") { dimension = "store" }
        create("bazaar") { dimension = "store" }
        create("play") { dimension = "store" }
        // نسخهٔ نصب مستقیم (لینک marketer.shahaban.com/marketer.apk)
        create("direct") { dimension = "store" }
    }

    buildTypes {
        // http بدون TLS (آدرس dev داخل شبکه مثل http://192.168.1.10:3501) فقط در بیلد debug
        debug {
            manifestPlaceholders["usesCleartext"] = "true"
            resValue("string", "webview_base_url", (project.findProperty("webviewUrl") as String?) ?: "http://10.0.2.2:3501")
        }
        release {
            manifestPlaceholders["usesCleartext"] = "false"
            resValue("string", "webview_base_url", (project.findProperty("webviewUrl") as String?) ?: "https://marketer.shahaban.com")
            signingConfigs.findByName("release")?.let { signingConfig = it }
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    kotlinOptions {
        jvmTarget = "11"
    }
}

dependencies {

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.androidx.activity)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.play.services.location)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    implementation(libs.okhttp)
    implementation(libs.androidx.work.runtime.ktx)
}
