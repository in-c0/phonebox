plugins {
    id("org.jetbrains.kotlin.jvm")
    application
}

// Runs the phone's wake loop (WakeStream + WakeVerifier, compiled from the Ambient sources) over a recorded
// corpus with desktop Vosk and the same Korean model, and writes bench.json for ops/incubate/engine.mjs.
sourceSets["main"].kotlin.srcDir("../ambient/src/main/java")
// journey replay (Journey.kt) also runs the awake half: Conductor, Segmenter, commands, and the session book it writes drafts to
sourceSets["main"].kotlin.srcDir("../app/src/main/java")
sourceSets["main"].kotlin.include("ambient/voice/Profiles.kt", "ambient/voice/WakeVerifier.kt", "ambient/voice/WakeStream.kt", "ambient/voice/WakeGrammar.kt", "ambient/voice/Confirm.kt",
    "ambient/voice/Conductor.kt", "ambient/voice/Commands.kt", "ambient/voice/Segmenter.kt", "ambient/voice/Eta.kt", "ambient/voice/HandoffPrompt.kt", "ambient/SessionBook.kt", "ambient/bench/**")

java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    implementation("com.alphacephei:vosk:0.3.45")
    implementation("net.java.dev.jna:jna:5.13.0")
    implementation("org.json:json:20240303")
}

tasks.register<JavaExec>("journey") {
    group = "verification"; description = "Replays user journeys through the app's own pipeline (see journey/README.md)"
    classpath = sourceSets["main"].runtimeClasspath; mainClass.set("ambient.bench.JourneyKt")
    jvmArgs("-Djna.encoding=UTF-8", "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8"); workingDir = rootProject.projectDir
    args("ambient-bench/journey/journey.json", "ambient-bench/journey/clips", (project.findProperty("record") as String?) ?: "ambient-bench/build/journey-record.json",
        "ambient/src/main/assets/wake-fillers.txt", (project.findProperty("tape") as String?) ?: "")
}

application {
    mainClass.set("ambient.bench.BenchKt")
    // Vosk returns UTF-8 through JNA; without this the JVM decodes Korean with the platform charset (Android is UTF-8 already)
    applicationDefaultJvmArgs = listOf("-Djna.encoding=UTF-8", "-Dfile.encoding=UTF-8")
}
