import org.jetbrains.kotlin.gradle.dsl.JvmTarget

/**
 * Detector request capture: unfiltered discovery model, the read-only capture recorder, the capture ZIP v2
 * writer/reader, the hex-aware redactor and the review preview. Pure JVM (no Android) so the same code runs
 * in unit tests and in `:tools:capture-to-driver`. See docs/design/DETECTOR_REQUEST_FLOW.md and
 * docs/drivers/CAPTURE_FORMAT.md.
 */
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

dependencies {
    api(project(":core:detector"))
    implementation(project(":core:codec"))
    implementation(project(":core:json"))
    api(libs.kotlinx.coroutines.core)
    api(libs.kotlinx.serialization.json)
    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.kotlinx.coroutines.test)
}
