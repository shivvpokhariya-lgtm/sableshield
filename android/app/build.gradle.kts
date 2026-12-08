plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.sableshield.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.sableshield.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1-prototype"

        // Native Cactus engine (Shruti): built from app/src/main/cpp.
        // arm64-v8a covers every modern phone; armeabi-v7a covers older
        // 32-bit phones. Needs the NDK + CMake (see cpp/CMakeLists.txt).
        ndk {
            abiFilters.add("arm64-v8a")
            abiFilters.add("armeabi-v7a")
        }
        externalNativeBuild {
            cmake {
                cppFlags.add("-O2")
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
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
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-ktx:1.9.2")
    // Speech recognition is Shruti on the native Cactus engine (Apache 2.0),
    // built from app/src/main/cpp — no speech-recognition dependency here.
}
