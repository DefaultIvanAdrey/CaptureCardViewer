plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "io.github.defaultivanadrey.capturecardviewer"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.defaultivanadrey.capturecardviewer"
        minSdk = 26
        targetSdk = 35
        versionCode = 3
        versionName = "2.1.0"
        // Native UVC libs ship for these ABIs; arm64 covers almost every modern phone.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Debug key so the CI APK installs out of the box. Use your own keystore for Play.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    packaging {
        jniLibs { useLegacyPackaging = true }
    }
}

dependencies {
    // Userspace UVC driver (libusb + libuvc): talks to the capture card over USB host
    // directly, like Noir, so it works on phones whose camera HAL hides external cameras.
    implementation("com.herohan:UVCAndroid:1.0.13")
    implementation("androidx.appcompat:appcompat:1.7.0")
}
