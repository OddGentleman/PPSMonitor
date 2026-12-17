plugins {
    id("com.android.application")
}

android {
    namespace = "ua.ppsmonitor"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "ua.ppsmonitor"
        // Android 8: Android TV boxes and phones from 2017 on.
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Sideloaded APK: signed with this computer's Android debug key. Keep using the same
            // computer for updates, or Android refuses to install over the old version.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    // tv/prepare.py writes the dashboard pages here; they are generated, not committed.
    sourceSets.getByName("main").assets.directories += "build/generated/pages"
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
