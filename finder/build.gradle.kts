plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.example.ddoefinder"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.example.ddoefinder"
        minSdk = 24
        targetSdk = 35
        versionCode = (System.getenv("DDOE_VERSION_CODE") ?: "4").toInt()
        versionName = System.getenv("DDOE_VERSION_NAME") ?: "1.0"
        buildConfigField("String", "SERVER_URL", "\"https://ddoe.nutvicecity.workers.dev\"")
        buildConfigField("String", "ADMIN_KEY", "\"${System.getenv("DDOE_ADMIN_KEY") ?: ""}\"")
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
    // nothing: the finder is an inert notice now (the tracker module was deleted)
}
