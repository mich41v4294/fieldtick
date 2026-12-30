import org.jetbrains.kotlin.gradle.dsl.JvmTarget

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

dependencies {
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
