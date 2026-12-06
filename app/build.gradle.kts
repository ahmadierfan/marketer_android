plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "com.fanavardade.marketer"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.fanavardade.marketer"
        minSdk = 27
        targetSdk = 34
        versionCode = 4
        versionName = "1.3"

        // آدرس‌ها هنگام بیلد قابل تعیین‌اند (بدون ویرایش سورس):
        //   ./gradlew assembleRelease -PwebviewUrl=https://marketer.example.com -PapiBaseUrl=https://api.example.com/api/crm/v1/company/
        // پیش‌فرض webviewUrl = آدرس امولاتور به marketer_app روی همین کامپیوتر (فقط تست).
        val webviewUrl = (project.findProperty("webviewUrl") as String?) ?: "http://10.0.2.2:3501"
        val apiBaseUrl = (project.findProperty("apiBaseUrl") as String?) ?: "https://api.shahaban.com/api/crm/v1/company/"
        resValue("string", "webview_base_url", webviewUrl)
        resValue("string", "api_base_url", apiBaseUrl)

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        // http بدون TLS (آدرس dev داخل شبکه مثل http://192.168.1.10:3501) فقط در بیلد debug
        debug {
            manifestPlaceholders["usesCleartext"] = "true"
        }
        release {
            manifestPlaceholders["usesCleartext"] = "false"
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
