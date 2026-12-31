plugins {
    id("com.android.application")
}

android {
    namespace = "io.github.mqmqgo.flymeduo.migration"
    compileSdk = 37

    defaultConfig {
        // Updating the old package gives this read-only exporter access to its preferences.
        applicationId = "io.github.yixing233.hyperduo"
        minSdk = 29
        targetSdk = 36
        versionCode = 10800
        versionName = "1.7.5-flyme.79-export"
    }

    sourceSets.getByName("main") {
        kotlin.directories.add("../backup")
        res.directories.add("../app/src/main/res")
    }

    signingConfigs {
        create("legacy") {
            storeFile = rootProject.file(".tools/debug.keystore")
            storePassword = "android"
            keyAlias = "hyperduo"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.getByName("legacy")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}

dependencies {
    implementation("androidx.activity:activity-ktx:1.13.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
}
