import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Fuzzing and robustness tests for every parser and codec in the JVM core modules.
// TEST-ONLY: nothing depends on this module, so Jazzer never reaches a shipped classpath.
//
//   gw.sh :core:fuzz:test                      regression mode: replays the small checked-in seed corpus (CI, seconds)
//   gw.sh :core:fuzz:fuzz                      coverage-guided fuzzing, every target for its maxDuration (nightly / local)
// Seeds live in src/test/resources/app/fieldtick/fuzz/<Class>Inputs/<target>/ (Jazzer's regression-mode layout).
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
    testImplementation(project(":core:model"))
    testImplementation(project(":core:export"))
    testImplementation(project(":core:geosearch"))
    testImplementation(project(":core:group"))
    testImplementation(project(":core:spake2"))
    testImplementation(project(":core:adb"))
    testImplementation(project(":core:capture"))
    testImplementation(project(":core:json"))
    testImplementation(project(":core:brother"))
    testImplementation(project(":core:protocol"))
    testImplementation(project(":core:detector"))
    testImplementation(project(":core:terrain"))
    testImplementation(project(":core:signal"))
    testImplementation(project(":core:audiopulse"))
    testImplementation(project(":core:car"))
    testImplementation(project(":core:detector-atom"))
    testImplementation(project(":core:detector-bgeigie"))
    testImplementation(project(":core:detector-gqgmc"))
    testImplementation(project(":core:detector-kc761"))
    testImplementation(project(":core:detector-lan"))
    testImplementation(project(":core:detector-linegeiger"))
    testImplementation(project(":core:detector-multigeiger"))
    testImplementation(project(":core:detector-opengamma"))
    testImplementation(project(":core:detector-radpro"))
    testImplementation(project(":core:detector-raysid"))
    testImplementation(project(":core:detector-scinticore"))
    testImplementation(project(":core:detector-shproto"))
    testImplementation(project(":core:wearbridge"))
    testImplementation(project(":core:integration-schema"))
    testImplementation(project(":core:integration-mqtt"))
    testImplementation(libs.zxing.core)
    testImplementation(libs.kotlinx.serialization.json)
    testImplementation(libs.kotlinx.coroutines.core)
    testImplementation(libs.kxml2)
    testImplementation(libs.jazzer.junit)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// Parsers that live in Android library modules but are plain Kotlin (no android.* imports): :core:fuzz is a JVM module
// and cannot depend on them, so the individual files are copied here (read-only) and compiled with the tests. A file that
// gains an Android import fails this module's compile: move the parser out of the file or drop it from the list.
val externalParserSources = listOf(
    "core/qr/src/main/kotlin/app/fieldtick/qr/QrDecoder.kt",
    "core/qr/src/main/kotlin/app/fieldtick/qr/QrEncoder.kt",
    "core/qr/src/main/kotlin/app/fieldtick/qr/FindLink.kt",
    "core/qr/src/main/kotlin/app/fieldtick/qr/LabelId.kt",
    "core/group-transport-lan/src/main/kotlin/app/fieldtick/group/transport/lan/LanFraming.kt",
    "core/group-transport-lan/src/main/kotlin/app/fieldtick/group/transport/lan/LanProtocol.kt",
    "core/group-transport-nearby/src/main/kotlin/app/fieldtick/group/transport/nearby/EndpointInfo.kt",
    "feature/map/src/main/kotlin/app/fieldtick/map/MapModels.kt",
    "feature/map/src/main/kotlin/app/fieldtick/map/GeoMath.kt",
    "feature/community/src/main/kotlin/app/fieldtick/community/data/CommunityModels.kt",
    "feature/community/src/main/kotlin/app/fieldtick/community/data/CommunityNames.kt",
    "feature/community/src/main/kotlin/app/fieldtick/community/data/DoseUnits.kt",
    "feature/community/src/main/kotlin/app/fieldtick/community/data/AreaGrid.kt",
    "feature/community/src/main/kotlin/app/fieldtick/community/data/LenientTime.kt",
    "feature/safecast/src/main/kotlin/app/fieldtick/safecast/data/SafecastJson.kt",
    "feature/safecast/src/main/kotlin/app/fieldtick/safecast/data/SafecastUnits.kt",
    "feature/zhava/src/main/kotlin/app/fieldtick/zhava/data/ZhavaJson.kt",
    "feature/zhava/src/main/kotlin/app/fieldtick/zhava/data/ZhavaUrls.kt",
)
val syncExternalParsers = tasks.register<Sync>("syncExternalParsers") {
    from(externalParserSources.map { rootProject.file(it) })
    into(layout.buildDirectory.dir("external-parsers"))
}
kotlin { sourceSets.named("test") { kotlin.srcDir(syncExternalParsers.map { it.destinationDir }) } }

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    maxHeapSize = "1g"
    // Jazzer instruments only the fuzz test's own package by default; the parsers live in app.fieldtick.* of other modules.
    // zxing (QR decoder) and kotlinx.serialization.json (community JSON) are instrumented too so the guidance reaches into them.
    systemProperty("jazzer.instrumentation_includes", "app.fieldtick.**:com.google.zxing.**:kotlinx.serialization.json.**")
    // "Regex injection" flags any Pattern.compile of fuzzer text; user-defined line-geiger patterns are a feature, and
    // RegexValidator (the target of that test) must compile them to judge them.
    systemProperty("jazzer.disabled_hooks", "com.code_intelligence.jazzer.sanitizers.RegexInjection")
    // Jazzer writes findings (crash-*, timeout-*, oom-*) next to the working directory; keep them in build/.
    workingDir = layout.buildDirectory.dir("fuzz-work").get().asFile.also { it.mkdirs() }
    // SeedGen (on demand): where to write regenerated seeds.
    providers.gradleProperty("fuzz.writeSeeds").orNull?.let { systemProperty("fuzz.writeSeeds", it) }
    systemProperty("fuzz.seedRoot", layout.projectDirectory.dir("src/test/resources").asFile.absolutePath)
}

// Coverage-guided runs. JAZZER_FUZZ=1 switches @FuzzTest from replaying seeds to mutating them, and Jazzer then runs
// only ONE fuzz test per JVM (the rest are skipped), so every @FuzzTest gets its own task and JVM:
//   gw.sh :core:fuzz:fuzz --continue                     all targets, one after the other (time = sum of their maxDuration)
//   gw.sh :core:fuzz:fuzzExportFuzzTestGpxRead           a single target (Gradle name: fuzz<Class><Method>)
// A finding fails that task and leaves crash-*/timeout-*/oom-* in build/fuzz-work/; copy the file into the target's seed
// directory (src/test/resources/app/fieldtick/fuzz/<Class>Inputs/<method>/) so regression mode replays it forever.
val fuzzTargets: List<Pair<String, String>> = fileTree("src/test/kotlin") { include("**/*FuzzTest.kt") }.files.sortedBy { it.name }.flatMap { file ->
    val cls = file.nameWithoutExtension
    Regex("""@FuzzTest[^\n]*\n\s*fun (\w+)""").findAll(file.readText()).map { cls to it.groupValues[1] }.toList()
}
val fuzzTasks = fuzzTargets.map { (cls, method) ->
    tasks.register<Test>("fuzz$cls${method.replaceFirstChar { it.uppercase() }}") {
        group = "verification"
        description = "Fuzzes $cls.$method for its maxDuration."
        testClassesDirs = sourceSets["test"].output.classesDirs
        classpath = sourceSets["test"].runtimeClasspath
        environment("JAZZER_FUZZ", "1")
        filter { includeTestsMatching("app.fieldtick.fuzz.$cls.$method") }
        outputs.upToDateWhen { false }
        testLogging { showStandardStreams = true }
    }
}
fuzzTasks.zipWithNext { a, b -> b.configure { mustRunAfter(a) } }
// One aggregate per test class (fuzzAll<Class>): the nightly workflow runs one matrix job per class so each class keeps its own
// cached corpus (build/fuzz-work/.cifuzz-corpus/app.fieldtick.fuzz.<Class>/<target>/).
fuzzTargets.map { it.first }.distinct().forEach { cls ->
    tasks.register("fuzzAll$cls") {
        group = "verification"
        description = "Fuzzes every target of $cls in turn."
        dependsOn(fuzzTasks.filter { it.name.startsWith("fuzz$cls") })
    }
}
tasks.register("fuzz") {
    group = "verification"
    description = "Fuzzes every target in turn (use --continue so one finding does not hide the rest)."
    dependsOn(fuzzTasks)
}
