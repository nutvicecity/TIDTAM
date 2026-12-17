plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.example.pikat"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.example.pikat"
        minSdk = 24
        targetSdk = 35
        versionCode = (System.getenv("DDOE_VERSION_CODE") ?: "1").toInt()
        versionName = System.getenv("DDOE_VERSION_NAME") ?: "1.0"
        // The Noad server (noad-server/, Worker "noad"); CI exports its real URL as NOAD_SERVER_URL.
        buildConfigField("String", "SERVER_URL", "\"${System.getenv("NOAD_SERVER_URL") ?: "https://noad.nutvicecity.workers.dev"}\"")
        // Lets this app (and only this app's data) talk to /api/gps/*; created by server/bootstrap.sh.
        buildConfigField("String", "GPS_KEY", "\"${System.getenv("DDOE_GPS_KEY") ?: ""}\"")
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

    lint { checkReleaseBuilds = false }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core:1.13.1")
}
