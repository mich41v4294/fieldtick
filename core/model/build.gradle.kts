import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    `java-test-fixtures`
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    // The canonical GeoPoint (re-exported as a typealias in app.fieldtick.model.coverage).
    api(project(":core:geo"))
    // runCatchingCancellable / rethrowIfCancellation (package app.fieldtick.model.coroutines), re-exported so every model user sees them.
    api(project(":core:lang"))
    implementation(project(":core:codec"))
    testImplementation(libs.junit)
    testImplementation(libs.truth)
}
