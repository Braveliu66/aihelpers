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
        versionCode = 1
        versionName = "0.1-dev"
    }
    buildTypes { debug { applicationIdSuffix = ".debug" } }
    sourceSets["debug"].assets.srcDir("../../.local/demo/public")
    buildFeatures { compose = true }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.10.01"))
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.compose.material3:material3")
    testImplementation("junit:junit:4.13.2")
}
