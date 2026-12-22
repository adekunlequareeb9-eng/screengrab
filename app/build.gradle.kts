plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.example.screengrab"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.example.screengrab"
        minSdk = 24
        targetSdk = 34
        versionCode = (project.findProperty("versionCodeOverride") as String?)?.toIntOrNull() ?: 1
        versionName = "1.0"
        ndk {
            // Phone processors only, to keep the text reader small.
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    // On-device text recognition; the model is inside the APK, so it works offline.
    implementation("com.google.mlkit:text-recognition:16.0.1")
}
