plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.alshami.tgcopier"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.alshami.tgcopier"
        minSdk = 26
        targetSdk = 34
        versionCode = 11
        versionName = "3.4"
    }

    buildTypes {
        release { isMinifyEnabled = false }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
