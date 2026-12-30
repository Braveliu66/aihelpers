plugins {
    id("com.android.application") version "9.3.0"
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.10"
}

android {
    namespace = "cn.youpu.campus"
    compileSdk { version = release(37) }
    val agentTest = providers.gradleProperty("youpuAgentTest").orNull == "true"
    val linuxProbe = providers.gradleProperty("youpuLinux").orNull == "true"
    val publicNet = providers.gradleProperty("youpuPublic").orNull == "true"
    val unified = providers.gradleProperty("youpuUnified").orNull == "true" ||
        providers.gradleProperty("youpuStudent").orNull == "true"
    require(!linuxProbe || publicNet && !unified) { "youpuLinux requires the paired-only build" }
    val accountApi = unified || (publicNet && !linuxProbe)
    defaultConfig {
        applicationId = if (accountApi) "cn.youpu.campus.student" else "cn.youpu.campus"
        buildConfigField("boolean", "STUDENT_API", accountApi.toString())
        minSdk = 26
        targetSdk = 37
        buildConfigField("int", "API_PORT", if (accountApi) "443" else "18765")
        versionCode = 33
        versionName = "0.33"
        testInstrumentationRunner = if (agentTest) "cn.youpu.campus.FrogAgentProbe" else "cn.youpu.campus.AgentLifecycleProbe"
        buildConfigField("boolean", "HITWH_PREVIEW", "false")
        buildConfigField("boolean", "PAIRED_API", "false")
        manifestPlaceholders["appName"] = "问小懂"
    }
    buildTypes { debug {
        val schoolProbe = providers.gradleProperty("youpuSchoolProbe").orNull == "true"
        val preview = providers.gradleProperty("youpuPreview").orNull == "true"
        require(!(accountApi || linuxProbe) || (!schoolProbe && !preview && providers.gradleProperty("youpuUsb").orNull != "true")) {
            "A public build cannot load preview, school probe or USB settings"
        }
        val firstSync = schoolProbe && providers.gradleProperty("youpuFirstSync").orNull == "true"
        val (suffix, port) = when {
            linuxProbe -> ".linuxprobe" to "0"
            accountApi -> ".debug" to "443"
            firstSync -> ".firstsync" to "18771"
            schoolProbe -> ".schoolprobe" to "18770"
            else -> ".debug" to "18765"
        }
        applicationIdSuffix = if (agentTest) ".frogtest" else suffix
        buildConfigField("int", "API_PORT", port)
        buildConfigField("boolean", "HITWH_PREVIEW", preview.toString())
        buildConfigField("boolean", "PAIRED_API", linuxProbe.toString())
        if (agentTest) manifestPlaceholders["appName"] = "奶蛙·测试"
        else if (linuxProbe) manifestPlaceholders["appName"] = "问小懂·Linux 演练"
        else manifestPlaceholders["appName"] = "问小懂·调试"
    } }
    val demo = if (providers.gradleProperty("youpuUsb").orNull == "true") "demo-usb" else "demo"
    sourceSets["main"].kotlin.srcDir("../shared/src/main/java")
    if (accountApi) {
        sourceSets["main"].resources.srcDir("../shared/src/main/resources")
        for (name in listOf("debug", "release")) sourceSets[name].manifest.srcFile("src/paired/AndroidManifest.xml")
    } else if (linuxProbe) sourceSets["debug"].manifest.srcFile("src/paired/AndroidManifest.xml")
    else sourceSets["debug"].assets.srcDir("../../.local/$demo/public")
    sourceSets["main"].resources.srcDirs("../../contracts/calendar", "../../contracts/avatar")
    buildFeatures { compose = true; buildConfig = true }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.10.01"))
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.work:work-runtime-ktx:2.10.1")
    implementation("androidx.compose.material3:material3")
    implementation("org.commonmark:commonmark-ext-gfm-tables:0.24.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
