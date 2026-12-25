import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "app.fieldtick.wear"
    compileSdk { version = release(37) { minorApiLevel = 2 } }

    defaultConfig {
        // Same applicationId as the phone app (required by the Wear Data Layer).
        applicationId = "app.fieldtick"
        minSdk = 30
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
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

    buildTypes {
        release {
            signingConfigs.findByName("release")?.let { signingConfig = it }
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
        unitTests.isReturnDefaultValues = true
        // Robolectric tests for the tile and complications need the merged resources.
        unitTests.isIncludeAndroidResources = true
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    implementation(project(":core:wearbridge"))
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

    // Tile + complications (watch-face surfaces).
    implementation(libs.wear.tiles)
    implementation(libs.wear.protolayout)
    implementation(libs.wear.protolayout.expression)
    implementation(libs.wear.protolayout.material3)
    implementation(libs.wear.complications.data.source.ktx)
    // Custom watch face (surfaces/FieldTickWatchFace): slots + the stock complication drawing.
    implementation(libs.wear.watchface)
    implementation(libs.wear.watchface.complications.rendering)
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
    // The test activity must be in the (debug) manifest that Robolectric merges.
    debugImplementation(libs.compose.ui.test.manifest)
}
