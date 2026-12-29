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

/** Leaf module: pure Kotlin, no dependencies, so every other module (including integration-schema) can use it. */
dependencies {
    testImplementation(libs.junit)
    testImplementation(libs.truth)
}
