import com.android.build.api.dsl.CommonExtension
import io.github.takahirom.roborazzi.RoborazziExtension

// ---- Security floors: build tooling -------------------------------------------------------------
// The plugin classpath (AGP with bundletool, jetifier and sdk-common; licensee with maven-model) carries old transitive
// libraries with known vulnerabilities, and AGP/licensee are already the newest releases. These constraints raise them
// to the floors in gradle/libs.versions.toml ("security-floors"); a constraint never lowers a version.
buildscript {
    dependencies {
        constraints {
            libs.bundles.security.floors.get().forEach { classpath(it) { because("security floor (gradle/libs.versions.toml)") } }
            classpath("com.google.guava:guava:${libs.versions.guavaFloor.get()}-jre") { because("GHSA-xxph-c9ww-hj94") }
        }
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.room) apply false
    alias(libs.plugins.roborazzi) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.licensee) apply false
    alias(libs.plugins.kover) apply false
    alias(libs.plugins.dependency.analysis) apply false
}

// ---- Version (single source of truth: version.txt) -----------------------------------------------
// version.txt holds the semantic version (e.g. 0.1.0) and is bumped by release-please (docs/RELEASING.md); never edit
// it by hand. :app, :wear and :wear-watchface read versionName/versionCode from here so phone and watch always match.
// base code = major * 1_000_000 + minor * 1_000 + patch (so 0.1.0 = 1000, 1.2.3 = 1_002_003), times 10 plus a form-factor digit
// (below); monotonic as long as
// minor and patch stay below 1000. A pre-release suffix (1.0.0-rc.1) is ignored for the code.
val appVersionName: String = file("version.txt").readText().trim()
val appVersionCode: Int = run {
    val m = Regex("""^(\d+)\.(\d+)\.(\d+)(?:[-+].*)?$""").matchEntire(appVersionName)
        ?: error("version.txt must hold a semantic version such as 0.1.0, found '$appVersionName'")
    val (major, minor, patch) = m.destructured
    require(minor.toInt() < 1000 && patch.toInt() < 1000) { "minor and patch must stay below 1000 for the versionCode scheme" }
    major.toInt() * 1_000_000 + minor.toInt() * 1_000 + patch.toInt()
}
extra["fieldtickVersionName"] = appVersionName
// Google Play needs a unique versionCode for every bundle uploaded to one listing, and the watch app ships in the phone
// app's listing (Wear OS form factor). So the last digit is the form factor: 0 = phone, 1 = watch, 2 = watch faces.
// 0.1.0 → phone 10000, watch 10001, faces 10002.
extra["fieldtickVersionCode"] = appVersionCode * 10
extra["fieldtickWearVersionCode"] = appVersionCode * 10 + 1
extra["fieldtickWatchFaceVersionCode"] = appVersionCode * 10 + 2

// ---- Release signing ------------------------------------------------------------------------------
// Phone and watch must be signed with the same key (Wear Data Layer). Both modules read this one
// configuration: Gradle properties `fieldtick.signing.*` or the environment variables below (CI sets
// them from secrets, see docs/RELEASING.md). Without all four, release builds stay unsigned and
// nothing else changes. Never commit a keystore.
fun signingValue(property: String, env: String): String? =
    (providers.gradleProperty(property).orNull ?: providers.environmentVariable(env).orNull)?.takeIf { it.isNotBlank() }

val releaseSigning: Map<String, String>? = run {
    val values = mapOf(
        "storeFile" to signingValue("fieldtick.signing.storeFile", "FIELDTICK_KEYSTORE_FILE"),
        "storePassword" to signingValue("fieldtick.signing.storePassword", "FIELDTICK_KEYSTORE_PASSWORD"),
        "keyAlias" to signingValue("fieldtick.signing.keyAlias", "FIELDTICK_KEY_ALIAS"),
        "keyPassword" to signingValue("fieldtick.signing.keyPassword", "FIELDTICK_KEY_PASSWORD"),
    )
    if (values.values.all { it != null }) values.mapValues { it.value!! } else null
}
extra["fieldtickReleaseSigning"] = releaseSigning

// ---- Google Play build switch -------------------------------------------------------------------
// `-Pfieldtick.playBuild=true` builds the Google Play flavour of the apps: everything that installs or
// updates the watch app *from the phone* is left out — the phone's Settings › Watch install flow, the
// Data Layer APK transfer (core/wearbridge ApkTransfer/ApkPusher/ApkAssembler), the ADB-over-Wi-Fi
// client (:core:adb), the watch's APK receiver/installer, its
// REQUEST_INSTALL_PACKAGES permission, manifest declarations and the related resources. Without the
// property (the default, what CI and sideload builds use) all of that is included. The task names
// are the same either way (:app:assembleDebug, :wear:assembleRelease, ...). Modules pick the
// `src/sideload` or `src/play` source set from this flag; see docs/RELEASING.md.
val playBuild: Boolean = providers.gradleProperty("fieldtick.playBuild").map { it.toBoolean() }.getOrElse(false)
extra["fieldtickPlayBuild"] = playBuild

// ---- Google Drive sync switch --------------------------------------------------------------------
// `-Pfieldtick.driveSync=true` adds the optional direct Google Drive sync (OAuth sign-in with AppAuth, the
// Drive REST client, a WorkManager uploader, the OAuth redirect activity and its Settings > Backup UI).
// DEFAULT IS OFF: without the property the apps contain no Drive/OAuth code or dependency at all and
// users back up with the Android share sheet / file picker. Composes with fieldtick.playBuild. Modules
// pick `src/drive` or `src/nodrive` from this flag; see docs/RELEASING.md.
val driveSync: Boolean = providers.gradleProperty("fieldtick.driveSync").map { it.toBoolean() }.getOrElse(false)
extra["fieldtickDriveSync"] = driveSync

// ---- Android Auto switch -------------------------------------------------------------------------
// `-Pfieldtick.androidAuto=true|false` includes or leaves out the Android Auto car app (Car App Library
// service, its manifest entries, car notifications and the androidx.car.app dependency). DEFAULT: ON for
// sideload builds, OFF whenever `fieldtick.playBuild=true` unless the property is given explicitly. The phone's
// own "car mode" (CarModeActivity) is not Android Auto and is in every build. The app module picks
// `src/auto` or `src/noauto`; see docs/ANDROID_AUTO.md and docs/RELEASING.md.
val androidAuto: Boolean = providers.gradleProperty("fieldtick.androidAuto").map { it.toBoolean() }.getOrElse(!playBuild)
extra["fieldtickAndroidAuto"] = androidAuto

// ---- Security floors: project configurations ---------------------------------------------------
// GitHub's dependency graph (dependency-graph.yml) reports every resolvable configuration of every project: runtime and
// test classpaths, KSP processor paths and AGP's androidLintTool. This rule raises each request for a library in the
// "security-floors" bundle, and for Guava, to at least the floor version; it never lowers one and leaves dynamic
// versions and ranges alone. Guava keeps the requested -jre / -android flavour.
val securityFloors: Map<String, String> = libs.bundles.security.floors.get().associate { "${it.group}:${it.name}" to it.version!! }
val guavaFloor: String = libs.versions.guavaFloor.get()
fun versionParts(version: String): List<Int> = version.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
fun isOlderThan(version: String, floor: String): Boolean {
    val a = versionParts(version)
    val b = versionParts(floor)
    for (i in 0 until maxOf(a.size, b.size)) {
        val d = a.getOrElse(i) { 0 } - b.getOrElse(i) { 0 }
        if (d != 0) return d < 0
    }
    return false
}
fun isPlainVersion(version: String?): Boolean =
    !version.isNullOrBlank() && version.none { it in "[]()+,*" } && !version.startsWith("latest.")
subprojects {
    configurations.configureEach {
        resolutionStrategy.eachDependency {
            val version = requested.version
            if (!isPlainVersion(version)) return@eachDependency
            val module = "${requested.group}:${requested.name}"
            if (module == "com.google.guava:guava") {
                if (isOlderThan(version!!, guavaFloor)) {
                    useVersion(guavaFloor + if (version.endsWith("-android")) "-android" else "-jre")
                    because("GHSA-xxph-c9ww-hj94: security floor (gradle/libs.versions.toml)")
                }
                return@eachDependency
            }
            val floor = securityFloors[module] ?: return@eachDependency
            if (isOlderThan(version!!, floor)) {
                useVersion(floor)
                because("security floor (gradle/libs.versions.toml)")
            }
        }
    }
}

// ---- README screenshot suite -------------------------------------------------------------------
// `*ReadmeShots` test classes render the curated README screens. They are skipped by every normal
// test run (`./gradlew build` stays fast) and are the only tests run when `readmeScreenshots` is
// requested (tools/readme-composer). Raw PNGs go to build/readme-screenshots/raw/<module>/, declared
// as a test-task output so a build-cache hit restores them instead of silently writing nothing.
// `-Pfieldtick.readmeShots` switches a single module's test task to the suite as well, e.g.
// `./gradlew :feature:live:testDebugUnitTest -Pfieldtick.readmeShots`.
val readmeShotsRequested = gradle.startParameter.taskNames.any { it.substringAfterLast(':') in setOf("readmeScreenshots", "storeAssets") } ||
    providers.gradleProperty("fieldtick.readmeShots").isPresent
subprojects {
    // Store listing renders per language: -Pfieldtick.shotLocale=cs|sk writes to raw-<lang>/ (English stays in raw/).
    val shotLocale = providers.gradleProperty("fieldtick.shotLocale").orNull?.takeIf { it != "en" }
    val rawDir = rootProject.layout.buildDirectory.dir("readme-screenshots/raw" + (shotLocale?.let { "-$it" } ?: "") + "/" + path.trim(':').replace(':', '-'))
    tasks.withType<Test>().configureEach {
        if (readmeShotsRequested) {
            filter {
                includeTestsMatching("*ReadmeShots")
                isFailOnNoMatchingTests = false
            }
            systemProperty("fieldtick.readme.out", rawDir.get().asFile.absolutePath)
            if (shotLocale != null) systemProperty("fieldtick.shot.locale", shotLocale)
            outputs.dir(rawDir)
            // Start clean, so a shot that moved to another module never lingers here as a duplicate.
            doFirst { rawDir.get().asFile.deleteRecursively() }
        } else {
            filter { excludeTestsMatching("*ReadmeShots") }
        }
    }
}

// ---- Screenshot goldens (Roborazzi) --------------------------------------------------------------
// Verification goldens are NOT stored in git. CI records them on `main` (job "screenshot-baseline" in
// .github/workflows/ci.yml) and publishes them as the `roborazzi-baseline` artifact; pull requests download
// that artifact into <module>/build/roborazzi-baseline and compare against it. Never record on a developer
// machine: font rendering differs between macOS and the Linux runner. gradle.properties sets
// `roborazzi.record.filePathStrategy=relativePathFromRoborazziContextOutputDirectory`, so every path a test
// passes to captureRoboImage() is resolved below `outputDir`; the compare/actual/diff images go to a separate
// directory so the baseline never contains them.
// A golden or a comparison must always be rendered, never restored from the build cache or skipped as up to date: when a
// Roborazzi task (recordRoborazziDebug, compareRoborazziDebug, ...) is requested, the test tasks of the screenshot modules
// always run. Everything they depend on (compilation, resources) stays cacheable, so CI no longer needs --no-build-cache.
val roborazziRequested = gradle.startParameter.taskNames.any { it.substringAfterLast(':').contains("Roborazzi") }

// ---- Test forks ----------------------------------------------------------------------------------
// Two test JVMs per test task (Gradle runs several tasks in parallel, 4 vCPU / 16 GB on a CI runner; the default test heap
// is 512 MB, modules that need more set their own). Not for the screenshot suites: their rendering is recorded and compared
// in dedicated jobs, one JVM keeps them as deterministic as before. A module can still set its own value.
subprojects {
    tasks.withType<Test>().configureEach {
        if (!readmeShotsRequested && !roborazziRequested) {
            maxParallelForks = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 2)
        }
    }
}
subprojects {
    plugins.withId("io.github.takahirom.roborazzi") {
        extensions.configure<RoborazziExtension>("roborazzi") {
            outputDir.set(layout.projectDirectory.dir("build/roborazzi-baseline"))
            compare { outputDir.set(layout.projectDirectory.dir("build/roborazzi-compare")) }
        }
        // Deterministic rendering inputs shared by every screenshot module: language, region, zone, encoding.
        // (Density, size, clock, locale of individual shots are pinned per test via @Config and screenshot-kit.)
        tasks.withType<Test>().configureEach {
            jvmArgs("-Duser.language=en", "-Duser.country=US", "-Duser.timezone=UTC", "-Dfile.encoding=UTF-8", "-Djava.awt.headless=true")
            if (roborazziRequested) {
                outputs.doNotCacheIf("Roborazzi screenshots are always rendered, never restored from the build cache") { true }
                outputs.upToDateWhen { false }
            }
        }
    }
}

// ---- Custom lint checks + baselines (tools/lint-rules, docs/LINT_RULES.md) ------------------------------------
// Every Android module gets `lintChecks(project(":tools:lint-rules"))`, so each lintDebug (CI included) runs the checks.
// A module's `lint-baseline.xml` lists the violations that existed when a check was added; lint then reports only new
// ones. A module without the file has no baseline. Regenerate or shrink the files with
//     ./gradlew updateLintBaseline -Pfieldtick.updateLintBaseline=true
// (the property activates the baseline path where the file does not exist yet). Never add entries by hand.
subprojects {
    val configureLint: Project.() -> Unit = {
        dependencies.add("lintChecks", project(":tools:lint-rules"))
        val baselineFile = file("lint-baseline.xml")
        if (baselineFile.exists() || providers.gradleProperty("fieldtick.updateLintBaseline").isPresent) {
            extensions.configure<CommonExtension>("android") { this.lint.baseline = baselineFile }
        }
    }
    pluginManager.withPlugin("com.android.application") { configureLint() }
    pluginManager.withPlugin("com.android.library") { configureLint() }
}

// ---- Dependency licence audit (cashapp/licensee) ---------------------------------------------------
// Applied to :app, :wear and :wear-watchface. `licenseeAndroidRelease` fails the build when a resolved runtime
// dependency has a licence that is not allowed below, and writes build/reports/licensee/<variant>/artifacts.json,
// which feeds the About screen, NOTICE and third_party_licenses/README.md (docs/RELEASING.md, "Licences").
// Adding a dependency with another licence fails here on purpose: review it, then allow it explicitly.
subprojects {
    plugins.withId("app.cash.licensee") {
        extensions.configure<app.cash.licensee.LicenseeExtension>("licensee") {
            // The allowances are shared by :app, :wear and :wear-watchface; each module uses only some of them.
            unusedAction(app.cash.licensee.UnusedAction.IGNORE)
            allow("Apache-2.0")
            allow("MIT")
            allow("MIT-0")
            allow("BSD-2-Clause")
            allow("BSD-3-Clause")
            // Google Play services (Wear Data Layer): proprietary Android SDK Licence; redistribution inside apps is permitted.
            allowUrl("https://developer.android.com/studio/terms.html") { because("Android Software Development Kit License of Google Play services") }
        }
    }
}

// ---- Generated documentation ---------------------------------------------------------------------
// The generators live in tools/readme-detectors (see CONTRIBUTING.md): `generateDocs` rewrites every
// `<!-- BEGIN GENERATED: id -->` region, `checkDocs` fails when one is stale. Add -Pdocs.full for the
// permissions table, which needs the merged manifests (`exportMergedManifests`, run once per build
// configuration). The screenshots are separate (`readmeScreenshots`, CI only) and not part of these tasks.
tasks.register("generateDocs") {
    group = "documentation"
    description = "Regenerates every generated documentation region."
    dependsOn(":tools:readme-detectors:generateDocs", ":tools:readme-composer:generateStoreListing")
}
tasks.register("checkDocs") {
    group = "documentation"
    description = "Fails when a generated documentation region or a generated watch face (watchface.xml) is stale."
    dependsOn(":tools:readme-detectors:checkDocs", ":tools:readme-composer:checkStoreListing", ":wear-watchface:checkWatchFaces")
}
// Old names, kept so existing scripts and docs keep working.
tasks.register("generateSupportedDetectors") {
    group = "documentation"
    description = "Alias of generateDocs."
    dependsOn("generateDocs")
}
tasks.register("checkSupportedDetectors") {
    group = "documentation"
    description = "Alias of checkDocs."
    dependsOn("checkDocs")
}

// Copies the merged release manifests of the phone and the watch to build/docs-input/manifests/<variant>/ for
// the permissions table. Default and Google Play builds differ through a global property, so run it twice:
//   ./gradlew exportMergedManifests
//   ./gradlew exportMergedManifests -Pfieldtick.playBuild=true -Pdocs.manifestVariant=play
val manifestVariant = providers.gradleProperty("docs.manifestVariant").getOrElse("default")
tasks.register<Copy>("exportMergedManifests") {
    group = "documentation"
    description = "Exports the merged release manifests for the permissions table (variant: -Pdocs.manifestVariant)."
    dependsOn(":app:processReleaseManifest", ":wear:processReleaseManifest")
    into(layout.buildDirectory.dir("docs-input/manifests/$manifestVariant"))
    from(project(":app").layout.buildDirectory.file("intermediates/merged_manifests/release/processReleaseManifest/AndroidManifest.xml")) { rename { "app.xml" } }
    from(project(":wear").layout.buildDirectory.file("intermediates/merged_manifests/release/processReleaseManifest/AndroidManifest.xml")) { rename { "wear.xml" } }
}

// Copies the licensee reports (resolved dependencies + licences) of the phone, the watch and the watch faces to
// build/docs-input/licensee/<config>/ for the NOTICE / third_party_licenses sections. The configuration name follows
// the build flags, so run it once per build configuration:
//   ./gradlew exportLicensee                                              (sideload)
//   ./gradlew exportLicensee -Pfieldtick.playBuild=true                   (play)
//   ./gradlew exportLicensee -Pfieldtick.driveSync=true                   (sideload-drive)
//   ./gradlew exportLicensee -Pfieldtick.playBuild=true -Pfieldtick.driveSync=true   (play-drive)
//   ./gradlew exportLicensee -Pfieldtick.playBuild=true -Pfieldtick.androidAuto=true  (play-auto)
//   ./gradlew exportLicensee -Pfieldtick.androidAuto=false                            (sideload-noauto)
// then `./gradlew generateDocs -Pdocs.full`. (.github/scripts/export-licensee.sh runs them all.)
// Android Auto is part of the name only when it differs from the default (sideload on, play off).
val licenseeConfig = (if (playBuild) "play" else "sideload") + (if (driveSync) "-drive" else "") +
    (if (androidAuto && playBuild) "-auto" else if (!androidAuto && !playBuild) "-noauto" else "")
tasks.register<Copy>("exportLicensee") {
    group = "documentation"
    description = "Exports the licensee dependency reports for the licence docs (config follows -Pfieldtick.playBuild / driveSync / androidAuto)."
    dependsOn(":app:licenseeAndroidRelease", ":wear:licenseeAndroidRelease", ":wear-watchface:licenseeAndroidAnalogRelease")
    into(layout.buildDirectory.dir("docs-input/licensee/$licenseeConfig"))
    from(project(":app").layout.buildDirectory.file("reports/licensee/androidRelease/artifacts.json")) { rename { "app.json" } }
    from(project(":wear").layout.buildDirectory.file("reports/licensee/androidRelease/artifacts.json")) { rename { "wear.json" } }
    from(project(":wear-watchface").layout.buildDirectory.file("reports/licensee/androidAnalogRelease/artifacts.json")) { rename { "wear-watchface.json" } }
}

// Opt-in: points git at .githooks (pre-commit runs the fast `checkDocs`). Not run automatically.
tasks.register<Exec>("installGitHooks") {
    group = "documentation"
    description = "Opt-in: sets core.hooksPath to .githooks so the pre-commit hook checks the generated docs."
    commandLine("git", "config", "core.hooksPath", ".githooks")
    workingDir = rootDir
}

// ---- Build-quality reports (informational, opt-in) ------------------------------------------------------
// Both are applied only on request, so the normal build, the required CI jobs and the build cache are untouched.
//
// Coverage (Kotlinx Kover): `./gradlew koverHtmlReportUnit koverXmlReportUnit -Pfieldtick.coverage=true` runs the
// debug unit tests of every module with unit tests under Kover and writes build/reports/kover/htmlUnit and
// reportUnit.xml at the root. See docs/RELEASING.md ("Coverage and dependency health").
val coverageRequested = providers.gradleProperty("fieldtick.coverage").map { it.toBoolean() }.getOrElse(false)
if (coverageRequested) {
    apply(plugin = "org.jetbrains.kotlinx.kover")
    // The Kover agent adds memory pressure; the default 512 MB test heap thrashes (hangs) on :app's Robolectric tests.
    subprojects { tasks.withType<Test>().configureEach { maxHeapSize = "3g" } }
    subprojects {
        if (file("src/test").isDirectory) {
            apply(plugin = "org.jetbrains.kotlinx.kover")
            extensions.configure<kotlinx.kover.gradle.plugin.dsl.KoverProjectExtension>("kover") {
                currentProject {
                    // Only the regular unit tests: not the benchmarks, fuzz replays or other Test-type tasks of a module.
                    instrumentation.disabledForTestTasks.addAll(provider {
                        tasks.withType<Test>().names.filter { it != "test" && it != "testDebugUnitTest" }
                    })
                    createVariant("unit") {
                        // Same detection as the CI shards (the Android plugin is not applied yet at this point).
                        if (Regex("""com\.android\.(library|application)|android\.(library|application)""").containsMatchIn(file("build.gradle.kts").readText())) add("debug") else add("jvm")
                    }
                }
            }
            rootProject.dependencies.add("kover", rootProject.project(path))
        }
    }
    extensions.configure<kotlinx.kover.gradle.plugin.dsl.KoverProjectExtension>("kover") {
        // Custom variant "unit" = the debug unit tests of every module (Android: variant debug, plain JVM: jvm), so the
        // release variants are never built or tested for coverage. The root aggregates it: koverHtmlReportUnit.
        currentProject { createVariant("unit") { } }
        reports {
            filters {
                excludes {
                    // Generated code, Room implementations, Compose previews, resources, test support.
                    classes(
                        "*.BuildConfig", "*.R", "*.R$*", "*.Manifest", "*.Manifest$*",
                        "*_Impl", "*_Impl$*", "*.*_Factory", "*.*_Factory$*", "*Hilt_*", "*.ComposableSingletons$*",
                        "*.databinding.*", "*\$\$serializer", "*.generated.*",
                    )
                    annotatedBy("androidx.compose.ui.tooling.preview.Preview", "androidx.compose.ui.tooling.preview.PreviewLightDark", "*.Preview*")
                    packages("*.testkit", "*.fixtures")
                }
            }
        }
    }
}

// Dependency analysis (com.autonomousapps.dependency-analysis): `./gradlew buildHealth -Pfieldtick.dependencyAnalysis=true`
// writes build/reports/dependency-analysis/build-health-report.{txt,json}. Informational; it never fails the build here.
if (providers.gradleProperty("fieldtick.dependencyAnalysis").map { it.toBoolean() }.getOrElse(false)) {
    apply(plugin = "com.autonomousapps.dependency-analysis")
    subprojects { apply(plugin = "com.autonomousapps.dependency-analysis") }
}
