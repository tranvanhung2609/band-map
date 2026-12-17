plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "app.bandmap"
    compileSdk = 35
    buildToolsVersion = "35.0.0"
    defaultConfig {
        applicationId = "app.bandmap"
        minSdk = 26
        targetSdk = 35
        // CI đặt từ tag (vd. v1.2.0 → versionName 1.2.0, versionCode = 100 + số lần chạy, để luôn cao hơn các bản cũ); build tay thì dùng mặc định
        versionCode = (System.getenv("BANDMAP_VERSION_CODE") ?: "1").toInt()
        versionName = System.getenv("BANDMAP_VERSION_NAME") ?: "2.0.0"
    }
    // Ký bản release bằng keystore từ biến môi trường (secrets trên GitHub). Không có thì dùng thẳng cấu hình "debug":
    // AGP chỉ tự tạo ~/.android/debug.keystore cho cấu hình debug, nên sao chép đường dẫn sang cấu hình khác sẽ lỗi
    // "Keystore file not found" trên máy CI mới tinh.
    val envKeystore = System.getenv("BANDMAP_KEYSTORE")?.takeIf { it.isNotBlank() && file(it).exists() }
    signingConfigs {
        if (envKeystore != null) create("release") {
            storeFile = file(envKeystore)
            storePassword = System.getenv("BANDMAP_KEYSTORE_PASSWORD")
            keyAlias = System.getenv("BANDMAP_KEY_ALIAS")
            keyPassword = System.getenv("BANDMAP_KEY_PASSWORD")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName(if (envKeystore != null) "release" else "debug")
        }
    }
    buildFeatures { aidl = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    packaging { resources.excludes += setOf("META-INF/versions/9/OSGI-INF/MANIFEST.MF") }
    testOptions { unitTests.isReturnDefaultValues = true }
}
dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.viewpager2:viewpager2:1.0.0")
    implementation("org.maplibre.gl:android-sdk:11.13.5")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    implementation("org.bouncycastle:bcprov-jdk18on:1.79")
    testImplementation("junit:junit:4.13.2")
}

// Đóng gói app band (rpk/dist/*.rpk, bản mới nhất) vào assets/bandmap.rpk để cài từ tab Kết nối
val copyRpk = tasks.register<Copy>("copyRpk") {
    val dist = file("../../rpk/dist")
    val newest = dist.listFiles { f -> f.name.endsWith(".rpk") }?.maxByOrNull { it.lastModified() }
    if (newest != null) { from(newest); rename { "bandmap.rpk" } }
    into("src/main/assets")
}
tasks.named("preBuild") { dependsOn(copyRpk) }
