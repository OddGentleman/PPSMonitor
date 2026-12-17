import java.util.Properties

plugins {
    id("com.android.application")
}

// Release signing: build.ps1 -Release creates a key outside the repository and passes its
// properties file here. Without it, release builds fall back to the debug key.
val releaseSigning = System.getenv("PPSMONITOR_SIGNING")?.let { file(it) }?.takeIf { it.isFile }
    ?.let { f -> Properties().apply { f.inputStream().use { load(it) } } }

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

    signingConfigs {
        if (releaseSigning != null) create("release") {
            storeFile = file(releaseSigning.getProperty("storeFile"))
            storePassword = releaseSigning.getProperty("storePassword")
            keyAlias = releaseSigning.getProperty("keyAlias")
            keyPassword = releaseSigning.getProperty("keyPassword")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Keep the same key for every release, or Android refuses to install an update.
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    // tv/prepare.py writes the dashboard pages here; they are generated, not committed.
    sourceSets.getByName("main").assets.directories += "build/generated/pages"
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
