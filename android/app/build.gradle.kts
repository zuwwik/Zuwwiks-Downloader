plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.zuwwiks.downloader"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.zuwwiks.downloader"
        minSdk = 29
        targetSdk = 36
        versionCode = 9
        versionName = "0.3.6"
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    val existingDebugKey = rootProject.file("../build/android/debug.keystore")
    if (existingDebugKey.isFile) {
        signingConfigs.getByName("debug") {
            storeFile = existingDebugKey
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        create("localRelease") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
            keepDebugSymbols += "**/*.so"
        }
    }
}

dependencies {
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.compose.material3:material3:1.5.0")
    implementation("androidx.compose.foundation:foundation:1.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
}
