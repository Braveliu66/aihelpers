plugins {
    id("com.android.application") version "9.3.0"
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.10"
}

android {
    namespace = "cn.youpu.admin"
    compileSdk { version = release(37) }
    defaultConfig {
        applicationId = "cn.youpu.admin"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "0.1"
        manifestPlaceholders["appName"] = "有谱审核"
    }
    // 已配对的开发包使用调试签名。正式版独立安装，保留原设备授权。
    buildTypes {
        release {
            applicationIdSuffix = ".review"
            manifestPlaceholders["appName"] = "有谱审核·正式版"
        }
    }
    buildFeatures { compose = true }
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
