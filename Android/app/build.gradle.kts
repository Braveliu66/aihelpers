plugins {
    id("com.android.application") version "9.3.0"
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.10"
}

android {
    namespace = "cn.youpu.campus"
    compileSdk { version = release(37) }
    defaultConfig {
        applicationId = "cn.youpu.campus"
        minSdk = 26
        targetSdk = 37
        versionCode = 13
        versionName = "0.13-dev"
        buildConfigField("boolean", "HITWH_PREVIEW", "false")
    }
    buildTypes { debug {
        applicationIdSuffix = ".debug"
        buildConfigField("boolean", "HITWH_PREVIEW", (providers.gradleProperty("youpuPreview").orNull == "true").toString())
    } }
    val demo = if (providers.gradleProperty("youpuUsb").orNull == "true") "demo-usb" else "demo"
    sourceSets["debug"].assets.srcDir("../../.local/$demo/public")
    buildFeatures { compose = true; buildConfig = true }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.10.01"))
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.work:work-runtime-ktx:2.10.1")
    implementation("androidx.compose.material3:material3")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
