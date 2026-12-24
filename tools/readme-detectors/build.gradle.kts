import org.jetbrains.kotlin.gradle.dsl.JvmTarget

/** Generates and checks the README section from metadata beside the detector drivers. */
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
    testImplementation(libs.truth)
}

val readme = rootProject.layout.projectDirectory.file("README.md")
val detectorMetadata = rootProject.fileTree("core") {
    include("**/*driver-metadata.json")
}

tasks.register<JavaExec>("generateSupportedDetectors") {
    group = "documentation"
    description = "Rebuilds the Supported detectors section in README.md from driver metadata."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("app.fieldtick.readme.detectors.MainKt")
    args(rootProject.projectDir.absolutePath)
    dependsOn(tasks.named("classes"))
    inputs.files(detectorMetadata)
    outputs.file(readme)
    // A manually edited or stale README must be repaired even when metadata has not changed.
    outputs.upToDateWhen { false }
}

tasks.register<JavaExec>("checkSupportedDetectors") {
    group = "documentation"
    description = "Fails when the Supported detectors section in README.md is stale."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("app.fieldtick.readme.detectors.MainKt")
    args(rootProject.projectDir.absolutePath, "--check")
    dependsOn(tasks.named("classes"))
    inputs.files(detectorMetadata)
    outputs.file(readme)
    // Check mode is a verification task, not a cacheable generation task.
    outputs.upToDateWhen { false }
}
