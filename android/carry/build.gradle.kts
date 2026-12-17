import java.util.zip.ZipFile

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
val backends = listOf("armv8.0_1", "armv8.2_1", "armv8.2_2", "armv8.6_1", "armv9.0_1", "armv9.2_1", "armv9.2_2").map { "ggml-cpu-android_$it" } + "ggml-vulkan"

// Carry Mobile: a local phone operator. Its own package, so it installs beside Ambient and shares none of its data.
android {
    namespace = "com.inc0.carry"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.inc0.carry"
        minSdk = 30            // accessibility screenshots and IME Enter
        targetSdk = 35
        versionCode = 10
        versionName = "0.5.0"
        ndk { abiFilters += "arm64-v8a" }
        externalNativeBuild { cmake {
            arguments += listOf("-DCMAKE_BUILD_TYPE=Release", "-DCMAKE_C_FLAGS_RELEASE=-O3 -DNDEBUG -g0", "-DCMAKE_CXX_FLAGS_RELEASE=-O3 -DNDEBUG -g0", "-DANDROID_STL=c++_shared", "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON")
            (project.findProperty("carryLlama") as String?)?.let { arguments += "-DFETCHCONTENT_SOURCE_DIR_LLAMA=$it" }
            (project.findProperty("carryWhisper") as String?)?.let { arguments += "-DFETCHCONTENT_SOURCE_DIR_WHISPER=$it" }
            // ggml opens these by name at run time. Nothing links them, so the plugin packages only the ones listed here.
            targets += listOf("carry") + backends
        } }
    }
    ndkVersion = "27.2.12479018"
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" } }
    packaging { jniLibs { useLegacyPackaging = true } }   // ggml scans nativeLibraryDir for its CPU and GPU libraries
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}

// An APK without its compute libraries builds and installs, then cannot load any model. Fail here instead.
androidComponents.onVariants { v ->
    val name = v.name.replaceFirstChar { it.uppercase() }
    val apks = v.artifacts.get(com.android.build.api.artifact.SingleArtifact.APK)
    val wanted = backends.map { "lib/arm64-v8a/lib$it.so" }
    val packed = tasks.register("check${name}Backends") {
        inputs.dir(apks)
        doLast {
            val apk = apks.get().asFile.walk().first { it.extension == "apk" }
            val have = ZipFile(apk).use { z -> z.entries().asSequence().map { e -> e.name }.toSet() }
            val missing = wanted - have
            check(missing.isEmpty()) { "missing from ${apk.name}: $missing" }
        }
    }
    afterEvaluate { tasks.named("assemble$name") { dependsOn(packed) } }
}
