plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.hilt)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.voicetranscript"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.voicetranscript"
        minSdk = 28
        targetSdk = 36
        // Aus dem Git-Tag (per CI) ableitbar, sonst Default fuer lokale/Debug-Builds.
        versionCode = System.getenv("VERSION_CODE")?.toInt() ?: 1
        versionName = System.getenv("VERSION_NAME") ?: "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        create("release") {
            val keystorePath = System.getenv("KEYSTORE_PATH")
            if (keystorePath != null) {
                storeFile = file(keystorePath)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // Nur signieren, wenn das Keystore (per CI-Secrets) bereitgestellt wird.
            if (System.getenv("KEYSTORE_PATH") != null) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_25
        targetCompatibility = JavaVersion.VERSION_25
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileSdkMinor = 1
    buildToolsVersion = "36.0.0"
    ndkVersion = "28.2.13676358"

    packaging {
        jniLibs {
            // Native Libs physisch nach nativeLibraryDir extrahieren, damit ggmls
            // ggml_backend_load_all_from_path() die libggml-cpu-*.so per Verzeichnis-
            // Scan findet (directory_iterator sieht nur echte Dateien). Ohne Extraktion
            // (Standard extractNativeLibs=false) schlägt das Enum auf vielen Geräten fehl.
            //
            // Trade-off: Das Flag wirkt APP-WEIT, d.h. auch die großen ffmpeg-Libs
            // (libavcodec/libavformat/...) werden komprimiert gepackt und bei der
            // Installation extrahiert -> größere Installationsgröße. AGP bietet keine
            // feinere Granularität; dieser Kompromiss wird bewusst akzeptiert, weil er
            // korrektes Backend-Loading auf allen Geräten garantiert.
            useLegacyPackaging = true
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    
    // Hilt
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.hilt.navigation.compose)

    // Room
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)

    // DataStore & Networking
    implementation(libs.datastore.preferences)
    implementation(libs.okhttp)
    implementation(libs.timber)
    
    implementation(project(":whisper-jni"))

    // FFmpeg for Audio Conversion
    implementation(libs.ffmpeg.kit.https)

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
