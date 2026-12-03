plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Ambient ships as its own small app, separate from PhoneBox: PhoneBox declares a notification
// listener and contacts access, which Play Protect's enhanced fraud protection blocks for sideloaded
// installs. Ambient only needs the microphone, notifications, coarse location and the network.
// The delivery state machine and encrypted store are shared with PhoneBox's sources, not copied.
// Release signing: AMBIENT_STORE_FILE / AMBIENT_STORE_PASSWORD / AMBIENT_KEY_ALIAS / AMBIENT_KEY_PASSWORD from
// gradle properties or the environment. The key lives in the private R2 bucket in-c0-signing-keys under
// ambient/android/ (Project-harness INFRA.md). Without it, release falls back to the debug key.
fun signingValue(name: String): String? = (project.findProperty(name) as String?) ?: System.getenv(name)

android {
    namespace = "net.oxog.phonebox.ambient"
    compileSdk = 35

    defaultConfig {
        applicationId = "net.oxog.phonebox.ambient"
        minSdk = 26
        targetSdk = 35
        versionCode = 15
        versionName = "0.2.10"
        externalNativeBuild { cmake {
            // -O3 instead of AGP's RelWithDebInfo (-O2), one shared libc++ for ggml's per-CPU libraries,
            // 16 KB-page-aligned ELF (Android 15+ devices).
            arguments += listOf("-DCMAKE_BUILD_TYPE=Release", "-DANDROID_STL=c++_shared", "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON")
        } }
        ndk { abiFilters += listOf("arm64-v8a") } // 64-bit phones only (every Android phone since ~2017); halves the download
    }

    sourceSets["main"].java.srcDir("../app/src/main/java/ambient")

    signingConfigs {
        val storeFile = signingValue("AMBIENT_STORE_FILE")
        if (storeFile != null && file(storeFile).exists()) {
            create("release") {
                this.storeFile = file(storeFile)
                storePassword = signingValue("AMBIENT_STORE_PASSWORD")
                keyAlias = signingValue("AMBIENT_KEY_ALIAS")
                keyPassword = signingValue("AMBIENT_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            // R8: shrinks and optimises the Kotlin/AndroidX bytecode (smaller dex, faster cold start).
            // Our own classes, Vosk and JNA are kept whole: JNI and JNA look them up by name.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
    buildFeatures { buildConfig = true }
    ndkVersion = "27.2.12479018"
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" } }
    // ggml picks its CPU variant by scanning nativeLibraryDir, so the .so files must be extracted on install.
    packaging { jniLibs { useLegacyPackaging = true } }
    lint { fatal += "NewApi" }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.annotation:annotation:1.9.1")
    implementation("com.alphacephei:vosk-android:0.3.75@aar")
    implementation("net.java.dev.jna:jna:5.13.0@aar")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
