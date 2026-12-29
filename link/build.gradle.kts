plugins {
    id("com.android.library")
}

android {
    namespace = "dev.k80.noir.dialer.link"
    compileSdk = 36
    defaultConfig { minSdk = 29 }
    buildFeatures { aidl = true }
}
