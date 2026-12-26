plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.miladub.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.miladub.app"
        minSdk = 29
        targetSdk = 34
        versionCode = 102
        versionName = "1.0.2"

        ndk {
            // Phones with Android 10+ are almost all arm64. Keep 32-bit ARM for older budget phones.
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        jniLibs {
            // Both sherpa-onnx and onnxruntime-android ship libonnxruntime.so.
            // Keep one copy; sherpa-onnx v1.13.5 bundles ONNX Runtime 1.27.x.
            pickFirsts += setOf("**/libonnxruntime.so")
        }
        resources {
            excludes += setOf(
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/AL2.0",
                "META-INF/LGPL2.1"
            )
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.all { test ->
            test.systemProperty("marian.dir", System.getProperty("marian.dir") ?: "")
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.9.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // Speech recognition, VAD and Persian TTS (prebuilt native libraries via JitPack).
    implementation("com.github.k2-fsa.sherpa-onnx:sherpa-onnx:v1.13.5")
    // ONNX Runtime for the English -> Persian translation model.
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.27.0")
    // Extract .tar.bz2 model archives on the phone.
    implementation("org.apache.commons:commons-compress:1.26.2")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
