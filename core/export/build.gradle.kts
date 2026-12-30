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
    implementation(project(":core:codec"))
    // XmlPull API: Android provides org.xmlpull in the framework, so it must NOT be packaged
    // (implementation would duplicate framework classes in the APK). Tests need a real parser.
    compileOnly(libs.kxml2)
    testImplementation(libs.kxml2)
    testImplementation(libs.junit)
    testImplementation(libs.truth)
}

// Optional external validation inputs (never required; tests that need them are skipped):
//   -Pfieldtick.realExports=<dir with real .rctrk / spectrum .xml exports>
//   -Pfieldtick.n42Xsd=<path to n42.xsd>   -Pfieldtick.gpxXsd=<path to gpx.xsd>
//   -Pfieldtick.sampleOut=<dir to write sample outputs to, for xmllint/SpecUtils checks>
//   -Pfieldtick.gpxBenchmark=true          runs the large-GPX import-path benchmark (gpxBenchmark task)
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
        includeTestsMatching("app.fieldtick.export.GpxReaderTest.largePrologCommentAndTrackCombinedStreamsInConstrainedHeap")
        includeTestsMatching("app.fieldtick.export.RcTrackTest.largeTsvTrackStreamsInConstrainedHeap")
        includeTestsMatching("app.fieldtick.export.GpxScanAndLimitsTest.documentOfExactly200MiBIsAcceptedInConstrainedHeap")
        includeTestsMatching("app.fieldtick.export.GpxScanAndLimitsTest.documentOneByteAbove200MiBIsRejectedCleanlyInConstrainedHeap")
        includeTestsMatching("app.fieldtick.export.GpxScanAndLimitsTest.hugeCommentInsideDocumentStreamsInConstrainedHeap")
        includeTestsMatching("app.fieldtick.export.layerindex.LayerIndexMemoryTest")
    }
    maxHeapSize = "128m"
}

// The big-layer pipeline in a heap smaller than the 60 MB budget plus JVM/test overhead:
// 1.06M waypoints (about 108 MiB of GPX) are indexed, opened and queried.
tasks.register<Test>("layerIndexMemoryTest") {
    group = "verification"
    description = "Indexes and queries a synthetic 1.06M-waypoint GPX in a 64 MiB heap."
    dependsOn(tasks.named("testClasses"))
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    filter { includeTestsMatching("app.fieldtick.export.layerindex.LayerIndexMemoryTest") }
    maxHeapSize = "64m"
}

tasks.named("check") {
    dependsOn("gpxMemoryTest")
}

// Large-GPX import-path benchmark. Runs the gated GpxImportBenchmarkTest with a roomy heap so the
// timings reflect parsing throughput rather than GC pressure from an undersized heap. Invoke with
//   ./gradlew :core:export:gpxBenchmark -Pfieldtick.gpxBenchmark=true
tasks.register<Test>("gpxBenchmark") {
    group = "verification"
    description = "Benchmarks the large-GPX import path (sniff + parse + BLOB read) for optimization tracking."
    dependsOn(tasks.named("testClasses"))
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    filter {
        includeTestsMatching("app.fieldtick.export.GpxImportBenchmarkTest")
        includeTestsMatching("app.fieldtick.export.layerindex.LayerIndexBenchmarkTest")
    }
    systemProperty("fieldtick.gpxBenchmark", "true")
    listOf("fieldtick.gpxBenchmarkBreakdown", "fieldtick.gpxBenchmarkPoints", "fieldtick.gpxBenchmarkLegacy").forEach { key ->
        providers.gradleProperty(key).orNull?.let { systemProperty(key, it) }
    }
    maxHeapSize = "3g"
}

// Benchmark on real, user-supplied GPX files (never committed). Invoke with
//   gw.sh :core:export:gpxRealBenchmark -Pfieldtick.gpxRealFiles=local-test-data/gpx/a.gpx,/abs/b.gpx   (local-test-data/ is gitignored)
tasks.register<Test>("gpxRealBenchmark") {
    group = "verification"
    description = "Times the GPX import and map-load paths, before vs after, on real files given by -Pfieldtick.gpxRealFiles."
    dependsOn(tasks.named("testClasses"))
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    filter {
        includeTestsMatching("app.fieldtick.export.GpxRealFileBenchmarkTest")
        includeTestsMatching("app.fieldtick.export.layerindex.LayerIndexRealFilesTest")
    }
    providers.gradleProperty("fieldtick.gpxRealFiles").orNull?.let { systemProperty("fieldtick.gpxRealFiles", it) }
    testLogging { showStandardStreams = true }
    maxHeapSize = providers.gradleProperty("fieldtick.gpxRealHeap").orNull ?: "4g"
}
