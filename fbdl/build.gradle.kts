plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.example.ddoefb"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.example.ddoefb"
        minSdk = 24
        targetSdk = 35
        versionCode = (System.getenv("DDOE_VERSION_CODE") ?: "4").toInt()
        versionName = System.getenv("DDOE_VERSION_NAME") ?: "1.0"
        // Phones only: keeps the bundled Python/ffmpeg native libraries to two ABIs.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        buildConfigField("String", "SERVER_URL", "\"https://ddoe.nutvicecity.workers.dev\"")
        // Authorises in-app updates of this build (same limited key as the barber app).
        buildConfigField("String", "CHANNEL_KEY", "\"${System.getenv("DDOE_BARBER_KEY") ?: ""}\"")
    }

    buildFeatures { buildConfig = true }

    // Same stable signing key as the other apps (created by server/bootstrap.sh).
    val keystore = System.getenv("DDOE_KEYSTORE")
    signingConfigs {
        if (keystore != null) {
            create("ddoe") {
                storeFile = file(keystore)
                storeType = "PKCS12"
                storePassword = System.getenv("DDOE_KS_PASS")
                keyAlias = "ddoe"
                keyPassword = System.getenv("DDOE_KS_PASS")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName(if (keystore != null) "ddoe" else "debug")
        }
    }

    // youtubedl-android runs python/ffmpeg from extracted native libraries.
    packaging { jniLibs { useLegacyPackaging = true } }

    lint { checkReleaseBuilds = false }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("io.github.junkfood02.youtubedl-android:library:0.18.1")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:0.18.1")
    implementation("androidx.core:core:1.13.1")
}
