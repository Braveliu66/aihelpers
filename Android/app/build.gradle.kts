plugins {
    id("com.android.application") version "9.3.0"
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.10"
}

android {
    namespace = "cn.youpu.campus"
    compileSdk { version = release(37) }
    val unified = providers.gradleProperty("youpuUnified").orNull == "true"
    val publicNet = unified || providers.gradleProperty("youpuPublic").orNull == "true"
    val student = providers.gradleProperty("youpuStudent").orNull == "true"
    require(!student || !publicNet) { "Student and paired configurations are exclusive" }
    val linuxProbe = providers.gradleProperty("youpuLinux").orNull == "true"
    require(!linuxProbe || publicNet && !unified) { "youpuLinux requires the paired-only build" }
    defaultConfig {
        applicationId = when {
            unified -> "cn.youpu.campus.publicnet"
            student -> "cn.youpu.campus.student"
            else -> "cn.youpu.campus"
        }
        buildConfigField("boolean", "STUDENT_API", (student || unified).toString())
        minSdk = 26
        targetSdk = 37
        buildConfigField("int", "API_PORT", if (unified) "0" else "18765")
        versionCode = 25
        versionName = "0.25-dev"
        testInstrumentationRunner = "cn.youpu.campus.AgentLifecycleProbe"
        buildConfigField("boolean", "HITWH_PREVIEW", "false")
        buildConfigField("boolean", "PAIRED_API", unified.toString())
        manifestPlaceholders["appName"] = "问小懂"
    }
    buildTypes { debug {
        val schoolProbe = providers.gradleProperty("youpuSchoolProbe").orNull == "true"
        val preview = providers.gradleProperty("youpuPreview").orNull == "true"
        require(!(publicNet || student) || (!schoolProbe && !preview && providers.gradleProperty("youpuUsb").orNull != "true")) {
            "A paired build cannot load preview, school probe or USB settings"
        }
        val firstSync = schoolProbe && providers.gradleProperty("youpuFirstSync").orNull == "true"
        val (suffix, port) = when {
            linuxProbe -> ".linuxprobe" to "0"
            publicNet -> ".publicnet" to "0"
            firstSync -> ".firstsync" to "18771"
            schoolProbe -> ".schoolprobe" to "18770"
            else -> ".debug" to "18765"
        }
        if (!unified) applicationIdSuffix = suffix
        buildConfigField("int", "API_PORT", port)
        buildConfigField("boolean", "HITWH_PREVIEW", preview.toString())
        buildConfigField("boolean", "PAIRED_API", publicNet.toString())
        if (linuxProbe) manifestPlaceholders["appName"] = "问小懂·Linux 演练"
        else if (!publicNet) manifestPlaceholders["appName"] = "问小懂·调试"
    } }
    val demo = if (providers.gradleProperty("youpuUsb").orNull == "true") "demo-usb" else "demo"
    if (student || unified) {
        val assetsDir = file("../../.local/student-public")
        require(assetsDir.list()?.toSet() == setOf("ca.pem", "endpoint.txt")) {
            "Student assets must contain only the public server CA and endpoint"
        }
        sourceSets["main"].assets.directories.add(assetsDir.path)
        for (name in listOf("debug", "release")) sourceSets[name].manifest.srcFile("src/paired/AndroidManifest.xml")
    } else if (publicNet) sourceSets["debug"].manifest.srcFile("src/paired/AndroidManifest.xml")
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
