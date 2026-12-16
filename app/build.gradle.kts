plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.example.ytmp3"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.example.ytmp3"
        minSdk = 24
        targetSdk = 35
        // CI sets these from the run number so every build is a newer in-app update.
        versionCode = (System.getenv("DDOE_VERSION_CODE") ?: "4").toInt()
        versionName = System.getenv("DDOE_VERSION_NAME") ?: "3.0"
        // Phones only: keeps the bundled Python/ffmpeg native libraries to two ABIs.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }

        // Invite / activation server (server/) and its license-signing public key.
        buildConfigField("String", "SERVER_URL", "\"https://ddoe.nutvicecity.workers.dev\"")
        buildConfigField("String", "LICENSE_PUBKEY", "\"${System.getenv("DDOE_PUBKEY") ?: ""}\"")
    }

    buildFeatures { buildConfig = true }

    // admin = the owner's app (creates invite links, never distributed)
    // guest = the app installed through invite links (must be activated)
    flavorDimensions += "role"
    productFlavors {
        create("admin") {
            dimension = "role"
            buildConfigField("boolean", "IS_ADMIN", "true")
            buildConfigField("String", "ADMIN_KEY", "\"${System.getenv("DDOE_ADMIN_KEY") ?: ""}\"")
            buildConfigField("boolean", "REQUIRE_LICENSE", "false")
            buildConfigField("boolean", "BRANDED", "false")
            buildConfigField("String", "CHANNEL_KEY", "\"\"")
        }
        // The owner's private build: everything the admin app has (separate app id, never distributed).
        create("personal") {
            dimension = "role"
            applicationIdSuffix = ".personal"
            buildConfigField("boolean", "IS_ADMIN", "true")
            buildConfigField("String", "ADMIN_KEY", "\"${System.getenv("DDOE_ADMIN_KEY") ?: ""}\"")
            buildConfigField("boolean", "REQUIRE_LICENSE", "false")
            buildConfigField("boolean", "BRANDED", "false")
            buildConfigField("String", "CHANNEL_KEY", "\"\"")
        }
        create("guest") {
            dimension = "role"
            applicationIdSuffix = ".guest"
            buildConfigField("boolean", "IS_ADMIN", "false")
            buildConfigField("String", "ADMIN_KEY", "\"\"")
            buildConfigField("boolean", "REQUIRE_LICENSE", "true")
            buildConfigField("boolean", "BRANDED", "false")
            buildConfigField("String", "CHANNEL_KEY", "\"\"")
        }
        // Stand-alone branded build (logo under the player + logo ticker every 45 s).
        // Not tied to the invite system: no activation, no invite screen.
        create("barber") {
            dimension = "role"
            applicationIdSuffix = ".barber"
            buildConfigField("boolean", "IS_ADMIN", "false")
            buildConfigField("String", "ADMIN_KEY", "\"\"")
            buildConfigField("boolean", "REQUIRE_LICENSE", "false")
            buildConfigField("boolean", "BRANDED", "true")
            // Authorises in-app updates of this build.
            buildConfigField("String", "CHANNEL_KEY", "\"${System.getenv("DDOE_BARBER_KEY") ?: ""}\"")
        }
    }

    // Stable signing key created by server/bootstrap.sh (kept in Cloudflare KV);
    // falls back to the debug key for local builds.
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

    lint {
        // Release builds shouldn't fail on lint; run ./gradlew lint separately.
        checkReleaseBuilds = false
    }

    compileOptions {
        // NewPipe Extractor uses java.nio/java.time APIs missing before Android 13.
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("io.github.junkfood02.youtubedl-android:library:0.18.1")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:0.18.1")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.core:core:1.13.1")
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-ui:1.4.1")
    implementation("androidx.media3:media3-session:1.4.1")
    implementation("com.github.teamnewpipe:NewPipeExtractor:v0.27.0")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.1.4")
}
