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

// Platform-independent audio logic (synth, phrases, scheduling), shared by the phone (:core:audio) and the
// watch (:wear). Pure JVM: no Android APIs, so the watch (minSdk 30) can use it without :core:audio.
dependencies {
    api(project(":core:model"))
    testImplementation(libs.junit)
    testImplementation(libs.truth)
}
