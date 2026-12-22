import java.security.MessageDigest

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
        // No 32-bit ABIs: whisper-jni does not support them. x86_64 is only needed for emulators.
        debug {
            // Installs next to the release app, which has a different signature.
            applicationIdSuffix = ".debug"
            ndk.abiFilters += listOf("arm64-v8a", "x86_64")
        }
        release {
            ndk.abiFilters += "arm64-v8a"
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
    // Lets JVM tests subclass ContextWrapper to redirect filesDir.
    testOptions.unitTests.isReturnDefaultValues = true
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
            // Unused C/C++ APIs from the sherpa-onnx AAR; libsherpa-onnx-jni.so does not link them.
            excludes += listOf("**/libsherpa-onnx-c-api.so", "**/libsherpa-onnx-cxx-api.so")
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

    // sherpa-onnx (Parakeet) liegt nicht auf Maven Central: AAR (58 MB) vom GitHub-Release
    // laden statt einchecken, per SHA-256 gegen manipulierte Downloads abgesichert.
    val sherpaAar = file("libs/sherpa-onnx-2.0.4.aar")
    if (!sherpaAar.exists()) {
        sherpaAar.parentFile.mkdirs()
        val tmp = File(sherpaAar.path + ".part")
        uri("https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.4/sherpa-onnx-2.0.4.aar")
            .toURL().openStream().use { input -> tmp.outputStream().use { input.copyTo(it) } }
        val sha = MessageDigest.getInstance("SHA-256").digest(tmp.readBytes())
            .joinToString("") { "%02x".format(it) }
        check(sha == "1a0408dd0b315e20c2f7a340476c56e5581e923f44e0dc38e9f7750640905efc") {
            tmp.delete(); "sherpa-onnx AAR: falsche Prüfsumme $sha"
        }
        tmp.renameTo(sherpaAar)
    }
    implementation(files(sherpaAar))

    // FFmpeg for Audio Conversion
    implementation(libs.ffmpeg.kit.https)

    testImplementation(libs.junit)
    // android.jar only contains stubs of org.json for JVM tests.
    testImplementation(libs.org.json)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
