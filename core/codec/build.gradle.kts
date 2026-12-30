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

// Dependency-free leaf: text and byte codecs (CSV, JSON string, XML escape, hex, endian-explicit byte reader/writer, checksums).
dependencies {
    testImplementation(libs.junit)
    testImplementation(libs.truth)
}
