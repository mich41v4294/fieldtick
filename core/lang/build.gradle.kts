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

// Dependency-free leaf: the cancellation-aware runCatching helper, the shared ExponentialBackoff and the erf maths that
// every module (including the pure-Kotlin leaves) may use.
dependencies {
    testImplementation(libs.junit)
    testImplementation(libs.truth)
}
