import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

// Pure-JVM pulse counting and pulse-height analysis on PCM audio (no Android APIs), plus a synthetic
// signal generator for tests and previews. Android capture lives in :core:audiopulse-android.
dependencies {
    testImplementation(libs.junit)
    testImplementation(libs.truth)
    // The app's own tick sound (Ricker clicks), to test acoustic feedback with the real waveform.
    testImplementation(project(":core:audiologic"))
}

tasks.test {
    maxHeapSize = "1g"
    // The signal-level tests stream minutes of synthetic audio; run classes in parallel.
    maxParallelForks = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4)
    testLogging { showStandardStreams = true }
}
