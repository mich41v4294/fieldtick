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

// Pure Kotlin/JVM: Brother raster protocol (QL / PT families), model + media tables, layout geometry and the
// print-job runner over an abstract byte link. No Android types, no third-party dependencies (clean-room from
// Brother's published Raster Command References; see docs/printing/BROTHER.md).
dependencies {
    testImplementation(testFixtures(project(":core:model")))
    testImplementation(libs.junit)
    testImplementation(libs.truth)
}
