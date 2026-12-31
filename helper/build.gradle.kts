import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "dev.k80.noir.dialer.helper"
    compileSdk = 36
    defaultConfig {
        applicationId = "dev.k80.noir.dialer.helper"
        minSdk = 29
        targetSdk = 36
        versionCode = 14
        versionName = "0.6.0.4"
    }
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
        aidl = true
    }
}

dependencies {
    implementation(project(":link"))
    implementation("androidx.core:core-ktx:1.18.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation(platform("androidx.compose:compose-bom:2026.05.01"))
    implementation("androidx.compose.material3:material3")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    testImplementation("junit:junit:4.13.2")
}
