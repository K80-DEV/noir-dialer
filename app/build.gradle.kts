import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "dev.k80.noir.dialer"
    compileSdk = 36
    defaultConfig {
        applicationId = "dev.k80.noir.dialer"
        minSdk = 29
        targetSdk = 36
        versionCode = 15
        versionName = "0.6.0.5"
    }
    // Only phones with 64 bits, as with NOIR. Every other kind would add another 35 MB.
    defaultConfig.ndk.abiFilters += "arm64-v8a"
    // Ringing melodies, test sounds and a picture that nothing here uses.
    androidResources.ignoreAssetsPattern = "!rings:!images:!toy-mono.wav:!hello8000.wav:!hello16000.wav:!incoming_chat.wav:!dont_wait_too_long.mkv"
    // The same lines in local.properties as for NOIR. Without it, the build is signed with the debug key.
    val keys = Properties().apply { rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use(::load) }
    val own = keys.getProperty("storeFile")?.let { place ->
        signingConfigs.create("release") {
            storeFile = file(place)
            storePassword = keys.getProperty("storePassword")
            keyAlias = keys.getProperty("keyAlias")
            keyPassword = keys.getProperty("keyPassword")
        }
    }
    buildTypes.getByName("release") { signingConfig = own ?: signingConfigs.getByName("debug") }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

android.testOptions.unitTests.isIncludeAndroidResources = true

dependencies {
    implementation("androidx.core:core-ktx:1.18.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation(platform("androidx.compose:compose-bom:2026.05.01"))
    implementation("androidx.compose.material3:material3")
    implementation("com.squareup.okhttp3:okhttp:5.3.2")
    implementation("com.github.mwiede:jsch:2.28.9")
    implementation("org.linphone:linphone-sdk-android:5.5.53")
    implementation(project(":link"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
}

// Robolectric changes the encryption of its whole process, so every class gets one of its own, several at a time.
tasks.withType<Test>().configureEach {
    forkEvery = 1
    maxParallelForks = 4
}
