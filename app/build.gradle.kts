import javax.inject.Inject
import org.gradle.process.ExecOperations
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.roborazzi)
    alias(libs.plugins.licensee)
}

android {
    namespace = "app.fieldtick"
    compileSdk { version = release(37) { minorApiLevel = 2 } }

    defaultConfig {
        // Phone and watch must share applicationId + signing key for the Wear Data Layer.
        applicationId = "app.fieldtick"
        minSdk = 31
        targetSdk = 37
        versionCode = rootProject.extra["fieldtickVersionCode"] as Int
        versionName = rootProject.extra["fieldtickVersionName"] as String
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // Release signing from the root build (same key for phone and watch); unsigned when not configured.
    @Suppress("UNCHECKED_CAST")
    val releaseSigning = rootProject.extra["fieldtickReleaseSigning"] as Map<String, String>?
    if (releaseSigning != null) {
        signingConfigs {
            create("release") {
                storeFile = rootProject.file(releaseSigning.getValue("storeFile"))
                storePassword = releaseSigning.getValue("storePassword")
                keyAlias = releaseSigning.getValue("keyAlias")
                keyPassword = releaseSigning.getValue("keyPassword")
            }
        }
    }

    // Local test of the shrunk release build (docs/RELEASING.md, "Testing the shrunk release build"): `-Pfieldtick.releaseTest=true`
    // signs the release variant with the debug key, so it installs over a debug build and pairs with a debug-signed watch,
    // points the instrumented tests (smoke suite) at it and adds proguard-release-test.pro. Never set in CI.
    val releaseTest = providers.gradleProperty("fieldtick.releaseTest").map { it.toBoolean() }.getOrElse(false)
    if (releaseTest) testBuildType = "release"

    buildTypes {
        release {
            // R8 code and resource shrinking, no renaming: rules and reasons in proguard-rules.pro.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Library classes the instrumentation APK borrows from the app (local release tests only).
            if (releaseTest) proguardFile("proguard-release-test.pro")
            signingConfig = if (releaseTest) signingConfigs.getByName("debug") else signingConfigs.findByName("release")
        }
    }

    // Per-processor sideload APKs. `-Pfieldtick.abiSplits=true` (the release workflow sets it for :app:assembleRelease
    // only) makes AGP emit one APK per listed ABI plus a universal one. They are for the GitHub release, which is not
    // uploaded to Play, so all share the phone versionCode on purpose. AGP ignores `splits` for bundles (Play splits by
    // ABI itself), and the Play build never enables them anyway. Debug builds stay universal (the property is off there).
    // armeabi-v7a gets no APK of its own: the universal APK covers 32-bit and x86 devices, and a v7a-only phone is rare.
    val abiSplits = rootProject.extra["fieldtickPlayBuild"] == false &&
        providers.gradleProperty("fieldtick.abiSplits").map { it.toBoolean() }.getOrElse(false)
    if (abiSplits) {
        splits {
            abi {
                isEnable = true
                reset()
                include("arm64-v8a")
                isUniversalApk = true
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }

    packaging {
        resources {
            // HiveMQ MQTT client pulls Netty jars that each carry INDEX.LIST / versions metadata.
            excludes += setOf(
                "META-INF/INDEX.LIST",
                "META-INF/io.netty.versions.properties",
            )
        }
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

// Ship LICENSE, NOTICE and third_party_licenses inside the APK (assets/licenses/) so the notices the
// Apache/BSD/MIT licences require travel with the binary; Settings > About > Full licence texts shows them.
abstract class CopyLicenceTexts : DefaultTask() {
    @get:InputFile abstract val licenceFile: RegularFileProperty
    @get:InputFile abstract val noticeFile: RegularFileProperty
    @get:InputDirectory abstract val textsDir: DirectoryProperty
    /** PRIVACY.md / PRIVACY.cs.md / PRIVACY.sk.md: shown offline by Settings > About > Privacy policy (assets/privacy/). */
    @get:InputFiles abstract val privacyFiles: ConfigurableFileCollection
    /** Google Play build: leave out the text that only the sideload build contains (the NOTICE "[Sideload builds only]" blocks, if any). */
    @get:Input abstract val playBuild: Property<Boolean>
    /** Default builds: leave out the text that only Drive-sync builds (-Pfieldtick.driveSync=true) contain (AppAuth). */
    @get:Input abstract val driveSync: Property<Boolean>
    /** Android Auto (-Pfieldtick.androidAuto): the "[Sideload builds only]" block lists the Car App Library, so a Play build that includes it keeps the block. */
    @get:Input abstract val androidAuto: Property<Boolean>
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun copy() {
        val out = outputDir.get().asFile.resolve("licenses")
        out.deleteRecursively()
        out.mkdirs()
        licenceFile.get().asFile.copyTo(out.resolve("LICENSE"))
        val privacyOut = outputDir.get().asFile.resolve("privacy")
        privacyOut.deleteRecursively()
        privacyOut.mkdirs()
        privacyFiles.files.forEach { it.copyTo(privacyOut.resolve(it.name)) }
        // NOTICE marks sideload-only text with "[Sideload builds only]" ... "[End of sideload-only text]" lines
        // and Drive-sync-only text with "[Drive sync builds only]" ... "[End of Drive-sync-only text]" lines.
        // A build that lacks the feature drops those blocks (and the markers); a build that has it keeps the block's text and drops only the marker lines.
        var skipping = false
        var skipEnd = ""
        val notice = noticeFile.get().asFile.readLines().filter { line ->
            val t = line.trim()
            when {
                skipping && t == skipEnd -> { skipping = false; false }
                skipping -> false
                t == "[Sideload builds only]" && playBuild.get() && !androidAuto.get() -> { skipping = true; skipEnd = "[End of sideload-only text]"; false }
                t == "[Drive sync builds only]" && !driveSync.get() -> { skipping = true; skipEnd = "[End of Drive-sync-only text]"; false }
                t == "[Sideload builds only]" || t == "[Drive sync builds only]" -> false
                t == "[End of sideload-only text]" || t == "[End of Drive-sync-only text]" -> false
                // Generated-section markers of docs generation (<!-- BEGIN GENERATED: id -->) are not part of the shipped text.
                t.startsWith("<!-- BEGIN GENERATED:") || t.startsWith("<!-- END GENERATED:") -> false
                else -> true
            }
        }
        check(!skipping) { "NOTICE: unterminated build-specific block" }
        out.resolve("NOTICE").writeText(notice.joinToString("\n", postfix = "\n"))
        textsDir.get().asFile.listFiles { f -> f.isFile && f.name.endsWith(".txt") }
            ?.forEach { it.copyTo(out.resolve(it.name)) }
    }
}
// Settings > About lists the libraries of the variant being built: assets/licenses/libraries.tsv is rendered from the
// licensee report (resolved dependencies) of that variant by the generator in tools/readme-detectors, so it follows
// the build flags (Play/sideload, Drive sync) automatically. Hand-written non-dependency credits are merged in
// feature/settings CuratedNotices.kt.
val licenceTool by configurations.creating { isCanBeConsumed = false }
dependencies { licenceTool(project(":tools:readme-detectors")) }

abstract class GenerateLibrariesList @Inject constructor(private val exec: ExecOperations) : DefaultTask() {
    @get:InputFile abstract val artifactsJson: RegularFileProperty
    @get:Classpath abstract val toolClasspath: ConfigurableFileCollection
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val out = outputDir.get().asFile.resolve("licenses")
        out.deleteRecursively()
        exec.javaexec {
            classpath = toolClasspath
            mainClass.set("app.fieldtick.readme.detectors.LicenceAssetMain")
            args(out.resolve("libraries.tsv").absolutePath, artifactsJson.get().asFile.absolutePath)
        }
    }
}

val copyLicenceTexts = tasks.register<CopyLicenceTexts>("copyLicenceTexts") {
    licenceFile.set(rootProject.layout.projectDirectory.file("LICENSE"))
    noticeFile.set(rootProject.layout.projectDirectory.file("NOTICE"))
    textsDir.set(rootProject.layout.projectDirectory.dir("third_party_licenses"))
    privacyFiles.from(rootProject.layout.projectDirectory.files("PRIVACY.md", "PRIVACY.cs.md", "PRIVACY.sk.md"))
    playBuild.set(rootProject.extra["fieldtickPlayBuild"] as Boolean)
    driveSync.set(rootProject.extra["fieldtickDriveSync"] as Boolean)
    androidAuto.set(rootProject.extra["fieldtickAndroidAuto"] as Boolean)
    outputDir.set(layout.buildDirectory.dir("generated/licenceAssets"))
}

// Google Play build (-Pfieldtick.playBuild=true, see the root build file): the phone app cannot install or
// update the watch app — no Settings › Watch install flow, no Data Layer APK transfer, no ADB-over-Wi-Fi
// client (:core:adb), no install strings. Sideload (default) builds add
// src/sideload; Play builds add the inert twins in src/play.
val playBuild = rootProject.extra["fieldtickPlayBuild"] as Boolean
val driveSync = rootProject.extra["fieldtickDriveSync"] as Boolean
// Android Auto car app (-Pfieldtick.androidAuto, default: on for sideload, off for Play builds, see the root build file):
// src/auto holds the Car App Library service, its screens, car notifications, manifest entries and strings;
// src/noauto the inert twin (no car code at all). The phone's own car mode (ui/car, :core:car) is in every build.
val androidAuto = rootProject.extra["fieldtickAndroidAuto"] as Boolean
if (androidAuto) {
    // Manifest overlay of the two build types (there is no src/debug or src/release manifest): merged like a build-type manifest.
    android.sourceSets.getByName("debug").manifest.srcFile("src/auto/AndroidManifest.xml")
    android.sourceSets.getByName("release").manifest.srcFile("src/auto/AndroidManifest.xml")
    // The car app's unit tests (they use androidx.car.app.testing) only exist in builds that contain the car app.
    android.sourceSets.getByName("test").kotlin.directories.add("src/testAuto/kotlin")
}
androidComponents {
    onVariants { variant ->
        val flavour = if (playBuild) "play" else "sideload"
        variant.sources.kotlin?.addStaticSourceDirectory("src/$flavour/kotlin")
        if (!playBuild) variant.sources.res?.addStaticSourceDirectory("src/sideload/res")
        // Direct Google Drive sync (-Pfieldtick.driveSync=true): src/drive holds the OAuth/Drive wiring, src/nodrive
        // the inert twin that default builds compile.
        variant.sources.kotlin?.addStaticSourceDirectory(if (driveSync) "src/drive/kotlin" else "src/nodrive/kotlin")
        if (driveSync) variant.sources.res?.addStaticSourceDirectory("src/drive/res")
        if (androidAuto) {
            variant.sources.kotlin?.addStaticSourceDirectory("src/auto/kotlin")
            variant.sources.res?.addStaticSourceDirectory("src/auto/res")
        } else {
            variant.sources.kotlin?.addStaticSourceDirectory("src/noauto/kotlin")
        }
        variant.sources.assets?.addGeneratedSourceDirectory(copyLicenceTexts, CopyLicenceTexts::outputDir)
        val variantName = variant.name.replaceFirstChar { it.uppercase() }
        val licensee = "licenseeAndroid$variantName"
        val librariesList = tasks.register<GenerateLibrariesList>("generate${variantName}LibrariesList") {
            dependsOn(licensee)
            artifactsJson.set(layout.buildDirectory.file("reports/licensee/android$variantName/artifacts.json"))
            toolClasspath.from(licenceTool)
            outputDir.set(layout.buildDirectory.dir("generated/librariesAssets/${variant.name}"))
        }
        variant.sources.assets?.addGeneratedSourceDirectory(librariesList, GenerateLibrariesList::outputDir)
    }
}

dependencies {
    constraints {
        implementation(libs.guava.android) { because("GHSA-xxph-c9ww-hj94: CameraX and Media3 pull in an affected Guava (fixed in 33.7.2)") }
    }
    implementation(project(":core:android"))
    implementation(project(":core:model"))
    implementation(project(":core:codec"))
    implementation(project(":core:terrain"))
    implementation(project(":core:net"))
    implementation(project(":core:appinfo"))
    implementation(project(":core:geosearch"))
    // RadiaCode byte protocol: only the driver uses it; tests drive its simulator directly.
    testImplementation(project(":core:protocol"))
    // Detector drivers (registry in AppGraph): one line per detector family.
    implementation(project(":core:detector"))
    implementation(project(":core:capture"))
    implementation(project(":core:detector-radiacode"))
    implementation(project(":core:detector-scinticore"))
    implementation(project(":core:detector-raysid"))
    implementation(project(":core:detector-atom"))
    implementation(project(":core:detector-kc761"))
    implementation(project(":core:detector-bgeigie"))
    implementation(project(":core:detector-multigeiger"))
    implementation(project(":core:detector-radpro"))
    implementation(project(":core:detector-gqgmc"))
    implementation(project(":core:detector-linegeiger"))
    implementation(project(":core:detector-lan"))
    implementation(project(":core:audiopulse"))
    implementation(project(":core:audiopulse-android"))
    implementation(project(":feature:audiopulse"))
    implementation(project(":core:detector-opengamma"))
    implementation(project(":core:detector-shproto"))
    implementation(libs.usb.serial.android)
    implementation(project(":feature:detectorinfo"))
    implementation(project(":feature:importer"))
    implementation(project(":feature:group"))
    implementation(project(":feature:linegeiger"))
    implementation(project(":core:signal"))
    implementation(project(":core:alarms"))
    implementation(project(":core:audio"))
    implementation(project(":core:data"))
    implementation(project(":core:prefs"))
    implementation(project(":core:location"))
    implementation(project(":core:wearbridge"))
    // ADB-over-Wi-Fi install of the watch app (cold install): sideload builds only.
    if (!playBuild) implementation(project(":core:adb"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:export"))
    implementation(project(":core:qr"))
    // Shared car-session core (docs/design/CAR_MODE.md): the Android Auto screens (app.fieldtick.carapp) read it through CarSessionHub.
    implementation(project(":core:car"))
    implementation(project(":core:group"))
    // Group mode transports (design docs/design/GROUP_MODE.md section 3): Google Nearby Connections and LAN (NSD + TCP).
    implementation(project(":core:group-transport-nearby"))
    implementation(project(":core:group-transport-lan"))
    // Direct Google Drive sync (AppAuth OAuth + Drive REST): only with -Pfieldtick.driveSync=true.
    // The contract types (DriveBackup...) are plain Kotlin with no Google dependency and always compile.
    implementation(project(":core:drive-api"))
    if (driveSync) implementation(project(":core:drive"))
    implementation(project(":core:integration-schema"))
    implementation(project(":core:integration-mqtt"))
    implementation(project(":feature:map"))
    implementation(project(":feature:live"))
    implementation(project(":feature:settings"))
    implementation(project(":feature:sessions"))
    implementation(project(":feature:spectrum"))
    implementation(project(":feature:community"))
    implementation(project(":feature:zhava"))
    implementation(project(":feature:safecast"))
    implementation(project(":feature:bfs"))
    // ---- records (sessions / finds / rocks / spectrum routes in app.fieldtick.ui.records) ----
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
    // ---- end records ----

    // FGS demo videos (src/androidTest, tools/fgs-videos): UiAutomator journeys recorded in CI.
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.uiautomator)
    // Smoke suite (annotation @Smoke): Accessibility Test Framework checks on every screen it visits.
    androidTestImplementation(libs.androidx.test.espresso.accessibility)
    androidTestCompileOnly(libs.guava.android.atf)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    // play-services pulls fragment 1.1 transitively; ActivityResult APIs need >= 1.3.
    implementation(libs.androidx.fragment)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material.icons.extended)
    implementation(libs.compose.material3.adaptive.navigation.suite)
    implementation(libs.compose.material3.adaptive)
    implementation(libs.compose.material3.adaptive.layout)
    implementation(libs.compose.material3.adaptive.navigation3)
    implementation(libs.navigation3.runtime)
    implementation(libs.navigation3.ui)
    implementation(libs.androidx.lifecycle.viewmodel.navigation3)
    implementation(libs.kotlinx.serialization.json)
    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)

    implementation(libs.kotlinx.coroutines.android)
    // FolderBackupWorker (automatic folder backup); previously reached only through :core:drive.
    implementation(libs.androidx.work.runtime.ktx)
    // Home-screen widget (app.fieldtick.widget): Glance with Material 3 dynamic colour.
    implementation(libs.androidx.glance.appwidget)
    implementation(libs.androidx.glance.material3)
    implementation(libs.kotlinx.coroutines.play.services)
    // Android Auto (app.fieldtick.carapp): templated "IoT" car app, no projected/automotive artifacts needed.
    // Only with -Pfieldtick.androidAuto (default for sideload builds; Play builds leave it out).
    if (androidAuto) {
        implementation(libs.androidx.car.app)
        testImplementation(libs.androidx.car.app.testing)
    }
    implementation(libs.play.services.wearable)
    // RemoteActivityHelper: opens the watch app at session start so its guard starts from the foreground.
    implementation(libs.wear.remote.interactions)

    // README screenshot suite (*ReadmeShots; run by ./gradlew readmeScreenshots).
    testImplementation(project(":tools:screenshot-kit"))
    testImplementation(project(":core:detector-testkit"))
    testImplementation(testFixtures(project(":core:group")))
    testImplementation(testFixtures(project(":core:prefs")))
    testImplementation(testFixtures(project(":core:designsystem")))
    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.roborazzi.junit.rule)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.compose.ui.test.manifest)
}
