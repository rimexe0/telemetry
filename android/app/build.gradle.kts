import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val samsungHealthSdk: File = rootProject.file("private/samsung-health-data-api-1.1.0.aar")

// Addresses come from -P, gradle.properties or android/local.properties.
val localProperties = Properties().also { properties ->
    rootProject.file("local.properties").takeIf { it.exists() }?.reader()?.use { properties.load(it) }
}
val commitCount: Int = providers.exec { commandLine("git", "rev-list", "--count", "HEAD") }
    .standardOutput.asText.get().trim().toInt()
fun setting(name: String): String? = (project.findProperty(name) ?: localProperties.getProperty(name))?.toString()
// The release this build is ("r97"): the release workflow's TAG, or -PreleaseTag.
// Other builds have none, so they never say an update is ready.
val releaseTag: String = (setting("releaseTag") ?: providers.environmentVariable("TAG").orNull)
    ?.trim()?.takeIf { Regex("r\\d+").matches(it) } ?: ""

android {
    namespace = "cyou.rime.telemetry.collector"
    // Material 3 1.5 (the Expressive theme) needs Android 17's APIs to compile against; targetSdk stays.
    compileSdk = 37

    buildFeatures {
        buildConfig = true
        compose = true
    }

    defaultConfig {
        applicationId = "cyou.rime.telemetry.collector"
        // Samsung's Health Data SDK needs Android 10.
        minSdk = if (samsungHealthSdk.exists()) 29 else 28
        targetSdk = 36
        // Every commit on main raises the version, so each release installs
        // over the last one.
        versionCode = commitCount
        versionName = "0.1.$commitCount"
        buildConfigField("String", "RELEASE_TAG", "\"$releaseTag\"")
        val telemetryServerUrl = setting("telemetryServerUrl")
            ?.trim()
            ?.trimEnd('/')
            ?.takeIf { it.isNotBlank() }
            ?: ""
        buildConfigField("String", "TELEMETRY_SERVER_URL", "\"$telemetryServerUrl\"")
        // Device requests go sealed through this relay (a Cloudflare Tunnel to
        // the server's sealed door), so the phone does not need Tailscale. The
        // key is the server's public key from its log line "Sealed device requests".
        val telemetryRelayUrl = setting("telemetryRelayUrl")?.trim()?.trimEnd('/')
            ?: ""
        val telemetryRelayKey = setting("telemetryRelayKey")?.trim()
            ?: ""
        buildConfigField("String", "TELEMETRY_RELAY_URL", "\"$telemetryRelayUrl\"")
        buildConfigField("String", "TELEMETRY_RELAY_KEY", "\"$telemetryRelayKey\"")
    }

    // Samsung Health is read directly through Samsung's Health Data SDK when
    // its file is in android/private/ (proprietary, so never committed);
    // without it the app builds with a reader that reports "not built in".
    val samsungSources = if (samsungHealthSdk.exists()) "src/samsung/java" else "src/samsungStub/java"
    sourceSets["main"].java.srcDir(samsungSources)
    sourceSets["main"].kotlin.srcDir(samsungSources)
}


dependencies {
    if (samsungHealthSdk.exists()) {
        implementation(files(samsungHealthSdk))
        implementation("org.jetbrains.kotlin:kotlin-parcelize-runtime:2.2.10")
        // The SDK's own dependencies, as openHealth's reader packages them.
        implementation("com.google.code.gson:gson:2.14.0")
        implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    }
    testImplementation("junit:junit:4.13.2")
    // JVM tests need real JSON behavior; Android's mockable jar only has stubs.
    testImplementation("org.json:json:20260814")
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    // Material 3 1.5: the Expressive theme and components for the Material You look.
    // (The 2026.11 BOM brings Compose 1.13, which needs the Android 37.1 platform.)
    implementation("androidx.compose.material3:material3:1.5.0")
    // The few icons the bars and buttons use (back, the places, add, close).
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.health.connect:connect-client:1.1.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.work:work-runtime-ktx:2.10.1")
    // The home-screen widget (Today's habits).
    implementation("androidx.glance:glance-appwidget:1.1.1")
    implementation("com.google.android.gms:play-services-wearable:19.0.0")
    // Scans the panel's setup QR; Google Play services shows the camera, so
    // the app needs no camera permission.
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
    // The map in the habit rule's place picker: OpenStreetMap tiles, no account or key.
    implementation("org.osmdroid:osmdroid-android:6.1.20")
}
