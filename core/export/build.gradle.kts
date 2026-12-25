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

dependencies {
    api(project(":core:model"))
    testImplementation(libs.junit)
    testImplementation(libs.truth)
}

// Optional external validation inputs (never required; tests that need them are skipped):
//   -Pfieldtick.realExports=<dir with real .rctrk / spectrum .xml exports>
//   -Pfieldtick.n42Xsd=<path to n42.xsd>   -Pfieldtick.gpxXsd=<path to gpx.xsd>
//   -Pfieldtick.sampleOut=<dir to write sample outputs to, for xmllint/SpecUtils checks>
tasks.withType<Test>().configureEach {
    listOf("fieldtick.realExports", "fieldtick.n42Xsd", "fieldtick.gpxXsd", "fieldtick.sampleOut").forEach { key ->
        providers.gradleProperty(key).orNull?.let { systemProperty(key, it) }
    }
}

// Xerces can buffer a complete comment, and non-streaming readers can materialise a whole export.
// Keep these regressions in a small dedicated heap so the normal test worker's larger default
// cannot hide comment-sized or document-sized allocations.
tasks.register<Test>("gpxMemoryTest") {
    group = "verification"
    description = "Runs the large GPX/track streaming regressions with a constrained heap."
    dependsOn(tasks.named("testClasses"))
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    filter {
        includeTestsMatching("app.fieldtick.export.GpxReaderTest.largePrologCommentDoesNotNeedCommentSizedHeap")
        includeTestsMatching("app.fieldtick.export.GpxReaderTest.largeGeneratedTrackStreamsInConstrainedHeap")
        includeTestsMatching("app.fieldtick.export.RcTrackTest.largeTsvTrackStreamsInConstrainedHeap")
    }
    maxHeapSize = "128m"
}

tasks.named("check") {
    dependsOn("gpxMemoryTest")
}
