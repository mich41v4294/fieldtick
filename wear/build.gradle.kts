import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.process.ExecOperations
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.io.ByteArrayOutputStream
import javax.xml.parsers.DocumentBuilderFactory
import javax.inject.Inject

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.roborazzi)
    alias(libs.plugins.licensee)
}

// `-Pfieldtick.releaseTest=true`: local test of the shrunk release build, signed with the debug key (see :app).
val releaseTest = providers.gradleProperty("fieldtick.releaseTest").map { it.toBoolean() }.getOrElse(false)

android {
    namespace = "app.fieldtick.wear"
    compileSdk { version = release(37) { minorApiLevel = 2 } }

    defaultConfig {
        // Same applicationId as the phone app (required by the Wear Data Layer).
        applicationId = "app.fieldtick"
        minSdk = 30
        targetSdk = 36
        versionCode = rootProject.extra["fieldtickWearVersionCode"] as Int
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

    if (releaseTest) testBuildType = "release"

    buildTypes {
        release {
            // R8 code and resource shrinking, no renaming: rules and reasons in proguard-rules.pro.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = if (releaseTest) signingConfigs.getByName("debug") else signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    // The watch picks its spoken/UI language at runtime (WatchAudio), so every language must ship in the base APK.
    bundle {
        language {
            enableSplit = false
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        // Robolectric tests for the tile and complications need the merged resources.
        unitTests.isIncludeAndroidResources = true
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

// WatchFaceColoursTest reads the watch-face generator and the generated faces: a change there must re-run it (no cached pass).
tasks.withType<Test>().configureEach {
    inputs.files(rootProject.file("wear-watchface/tools/gen_watchface.py"), rootProject.fileTree("wear-watchface/src"))
        .withPathSensitivity(PathSensitivity.RELATIVE)
}

// Google Play build (-Pfieldtick.playBuild=true, see the root build file): the watch app cannot receive
// an APK from the phone — no receiver/installer code, no REQUEST_INSTALL_PACKAGES, no receiver
// declaration, no install strings. Sideload (default) builds add src/sideload; Play adds the no-op hook.
val playBuild = rootProject.extra["fieldtickPlayBuild"] as Boolean
androidComponents {
    onVariants { variant ->
        val bundleFaces = tasks.register<BundleWatchFaces>("bundleWatchFaces${variant.name.replaceFirstChar { it.uppercase() }}") {
            marketplacePackage.set(variant.applicationId)
            faces.set(watchFaceFlavours)
            apkRoot.set(watchFaceProject.layout.buildDirectory.dir("outputs/apk"))
            sourceRoot.set(watchFaceProject.layout.projectDirectory.dir("src"))
            // Always the release build of the faces: the debug build keeps code-less R classes that fail validation.
            val assemble = watchFaceFlavours.map { ":wear-watchface:assemble${it.replaceFirstChar { c -> c.uppercase() }}Release" }
            apkDirs.from(watchFaceFlavours.map { apkRoot.dir("$it/release") }).builtBy(assemble)
            faceResources.from(
                watchFaceFlavours.map { watchFaceProject.fileTree("src/$it/res") { include("drawable-nodpi/preview.png", "values*/strings.xml") } },
            )
            validator.from(watchFaceValidator)
        }
        variant.sources.assets?.addGeneratedSourceDirectory(bundleFaces, BundleWatchFaces::outputDir)
        val flavour = if (playBuild) "play" else "sideload"
        variant.sources.kotlin?.addStaticSourceDirectory("src/$flavour/kotlin")
        if (!playBuild) {
            variant.sources.res?.addStaticSourceDirectory("src/sideload/res")
            variant.sources.manifests.addStaticManifestFile("src/sideload/AndroidManifest.xml")
        }
        // Local release-test builds (debug-signed, never distributed) also get the shell-only demo feed, so the
        // shrunk build can be driven and profiled on an emulator without a paired phone (docs: src/debug).
        if (releaseTest && variant.buildType == "release") {
            variant.sources.kotlin?.addStaticSourceDirectory("src/debug/kotlin")
            variant.sources.manifests.addStaticManifestFile("src/debug/AndroidManifest.xml")
        }
    }
}

// ---- Bundled watch faces (Watch Face Push, Wear OS 6) -----------------------------------------------------
// Every product flavour of :wear-watchface is one watch face. The release APK of each is copied into this app's assets
// (assets/watchfaces/<face>.apk) together with its preview PNG and a validation token made by the official validator CLI
// (build time only, not shipped) against this app's applicationId, plus a catalogue, assets/watchfaces/faces.json, that the
// watch app reads at runtime (WatchFaceCatalogue). Flavours are discovered, not listed: a new face needs no change here.
val watchFaceValidator: Configuration = configurations.create("watchFaceValidator") {
    isCanBeConsumed = false
    isCanBeResolved = true
}

evaluationDependsOn(":wear-watchface")
val watchFaceProject = project(":wear-watchface")
val watchFaceFlavours: List<String> = watchFaceProject.extensions
    .getByType<com.android.build.api.dsl.ApplicationExtension>().productFlavors.names.sorted()

/**
 * Copies the face APKs to assets, makes their validation tokens and writes faces.json. Cacheable: same APKs, same
 * validator, same application id give the same output, so debug, release and CI builds reuse one run.
 */
@CacheableTask
abstract class BundleWatchFaces @Inject constructor(private val exec: ExecOperations) : DefaultTask() {
    /** The face package must be `<marketplace package>.watchfacepush.<face>`; the token is bound to this package. */
    @get:Input abstract val marketplacePackage: Property<String>

    @get:Input abstract val faces: ListProperty<String>

    /** `:wear-watchface` build/outputs/apk: `<face>/release/` holds the signed APK and AGP's output-metadata.json. */
    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE) abstract val apkDirs: ConfigurableFileCollection

    /** Preview PNG and the localised `watch_face_name` of each face (`src/<face>/res/...`). */
    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE) abstract val faceResources: ConfigurableFileCollection

    @get:Internal abstract val apkRoot: DirectoryProperty

    @get:Internal abstract val sourceRoot: DirectoryProperty

    @get:Classpath abstract val validator: ConfigurableFileCollection

    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun bundle() {
        val out = outputDir.get().asFile.resolve("watchfaces")
        out.deleteRecursively()
        out.mkdirs()
        val jar = validator.singleFile
        val java = File(System.getProperty("java.home"), "bin/java").absolutePath
        val entries = faces.get().sorted().map { face ->
            val apkDir = apkRoot.get().asFile.resolve("$face/release")
            val meta = JsonSlurper().parse(apkDir.resolve("output-metadata.json")) as Map<*, *>
            val element = (meta["elements"] as List<*>).single() as Map<*, *>
            val apk = apkDir.resolve(element["outputFile"] as String)
            check(!apk.name.endsWith("-unsigned.apk")) { "Watch face $face is unsigned (${apk.name}); it could not be installed." }
            val packageName = meta["applicationId"] as String
            val expected = "${marketplacePackage.get()}.watchfacepush."
            check(packageName.startsWith(expected)) {
                "Watch face $face has package $packageName; Watch Face Push needs $expected<face> (set applicationId in :wear-watchface)."
            }
            val log = ByteArrayOutputStream()
            val result = exec.exec {
                commandLine(java, "-jar", jar.absolutePath, "--apk_path=${apk.absolutePath}", "--package_name=${marketplacePackage.get()}")
                standardOutput = log
                errorOutput = log
                isIgnoreExitValue = true
            }
            val text = log.toString(Charsets.UTF_8)
            val token = Regex("generated token: (\\S+)").find(text)?.groupValues?.get(1)
            check(result.exitValue == 0 && token != null) { "Watch Face Push validation of $face failed:\n$text" }
            apk.copyTo(out.resolve("$face.apk"))
            val res = sourceRoot.get().asFile.resolve("$face/res")
            val preview = res.resolve("drawable-nodpi/preview.png")
            check(preview.isFile) { "Watch face $face has no ${preview.relativeTo(sourceRoot.get().asFile)} (shown in the watch app)" }
            preview.copyTo(out.resolve("$face.png"))
            // Localised names: values/ is the default (""), values-xx/ the language xx.
            val names = sortedMapOf<String, String>()
            res.listFiles { f -> f.isDirectory && (f.name == "values" || Regex("values-[a-z]{2,3}").matches(f.name)) }.orEmpty().forEach { dir ->
                val strings = dir.resolve("strings.xml")
                if (strings.isFile) {
                    val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(strings).getElementsByTagName("string")
                    for (i in 0 until nodes.length) {
                        val node = nodes.item(i) as org.w3c.dom.Element
                        if (node.getAttribute("name") == "watch_face_name") names[dir.name.removePrefix("values").removePrefix("-")] = node.textContent
                    }
                }
            }
            check(names.containsKey("")) { "Watch face $face has no watch_face_name in values/strings.xml" }
            mapOf(
                "id" to face,
                "package" to packageName,
                "versionCode" to (element["versionCode"] as Number).toLong(),
                "apk" to "watchfaces/$face.apk",
                "preview" to "watchfaces/$face.png",
                "token" to token,
                "names" to names,
            )
        }
        out.resolve("faces.json").writeText(JsonOutput.prettyPrint(JsonOutput.toJson(mapOf("faces" to entries))) + "\n")
    }
}

dependencies {
    watchFaceValidator(libs.watchface.validator.cli)
    implementation(project(":core:android"))
    implementation(project(":core:wearbridge"))
    implementation(project(":core:appinfo"))
    // One typed key-value store over the watch's SharedPreferences files (shared with the phone app).
    implementation(project(":core:prefs"))
    // Pure synth + phrase tables for the optional watch speaker (shared with the phone).
    implementation(project(":core:audiologic"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.wear.compose.material3)
    implementation(libs.wear.compose.foundation)
    implementation(libs.wear.ongoing)
    // AmbientLifecycleObserver: works through the classic wearable support library as well as
    // wear-sdk (Compose Foundation's own ambient manager needs wear-sdk unconditionally).
    implementation(libs.wear)
    implementation(libs.androidx.fragment)
    // BridgingManager: keeps the phone's survey notification off the watch while this app shows its own.
    implementation(libs.wear.phone.interactions)
    // Watch Face Push (Wear OS 6): installs the bundled watch faces into the app's one slot.
    implementation(libs.wear.watchfacepush)

    // Tile + complications (watch-face surfaces).
    implementation(libs.wear.tiles)
    implementation(libs.wear.protolayout)
    implementation(libs.wear.protolayout.expression)
    implementation(libs.wear.protolayout.material3)
    implementation(libs.wear.complications.data.source.ktx)
    implementation(libs.wear.tiles.tooling.preview)
    debugImplementation(libs.wear.tiles.tooling)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.play.services)
    implementation(libs.play.services.wearable)

    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.wear.tiles.testing)
    testImplementation(libs.wear.tiles.renderer)
    // Compose screenshot tests (Robolectric native graphics).
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.roborazzi.junit.rule)
    // The test activity must be in the (debug) manifest that Robolectric merges.
    debugImplementation(libs.compose.ui.test.manifest)

    // FGS demo videos (src/androidTest, tools/fgs-videos).
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.uiautomator)
}

