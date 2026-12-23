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

// Reusable conformance tests: driver modules add this as a testImplementation dependency and
// subclass DetectorConformanceSuite. JUnit/Truth/coroutines-test are API on purpose.
dependencies {
    api(project(":core:detector"))
    api(libs.junit)
    api(libs.truth)
    api(libs.kotlinx.coroutines.test)
}
