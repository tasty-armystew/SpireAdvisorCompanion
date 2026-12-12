plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.spireadvisor.companion"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.spireadvisor.companion"
        minSdk = 24
        // targetSdk 28 allows executing the bundled Termux ARM64 Python binary from app filesDir on Android 10+
        targetSdk = 28
        versionCode = 26
        versionName = "0.1.6-beta4"

        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    signingConfigs {
        create("release") {
            val ksPath = System.getenv("KEYSTORE_FILE") ?: "../release.jks"
            val ksFile = file(ksPath)
            if (ksFile.exists()) {
                storeFile = ksFile
                storePassword = System.getenv("KEYSTORE_PASSWORD") ?: "spire1234"
                keyAlias = System.getenv("KEY_ALIAS") ?: "spireadvisor"
                keyPassword = System.getenv("KEY_PASSWORD") ?: "spire1234"
            }
        }
    }

    buildTypes {
        release {
            val ksFile = file(System.getenv("KEYSTORE_FILE") ?: "../release.jks")
            if (ksFile.exists()) {
                signingConfig = signingConfigs.getByName("release")
            }
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    androidResources {
        noCompress += listOf("tgz", "tar.gz", "gz")
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("com.google.android.material:material:1.11.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")
}
