import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.roborazzi)
}

android {
    namespace = "app.fieldtick.settings"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig { minSdk = 31 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all { it.maxHeapSize = "2g" }
        }
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

// Google Play build (-Pfieldtick.playBuild=true, see the root build file): no "Install on watch" button
// or its label. Sideload (default) builds add src/sideload; Play builds add the empty twin in src/play.
val playBuild = rootProject.extra["fieldtickPlayBuild"] as Boolean
// Direct Google Drive sync (-Pfieldtick.driveSync=true): src/drive holds its Backup-screen section, strings and
// the AppAuth notice; default builds compile the empty twins in src/nodrive.
val driveSync = rootProject.extra["fieldtickDriveSync"] as Boolean
androidComponents {
    onVariants { variant ->
        val flavour = if (playBuild) "play" else "sideload"
        variant.sources.kotlin?.addStaticSourceDirectory("src/$flavour/kotlin")
        if (!playBuild) variant.sources.res?.addStaticSourceDirectory("src/sideload/res")
        if (driveSync) {
            variant.sources.kotlin?.addStaticSourceDirectory("src/drive/kotlin")
            variant.sources.res?.addStaticSourceDirectory("src/drive/res")
        } else {
            variant.sources.kotlin?.addStaticSourceDirectory("src/nodrive/kotlin")
        }
    }
}

dependencies {
    implementation(project(":core:designsystem"))
    implementation(project(":core:model"))
    // Machine-readable text (the ISO-8601 UTC timestamps of the diagnostics log export).
    implementation(project(":core:codec"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.extended)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)

    // README screenshot suite (*ReadmeShots; run by ./gradlew readmeScreenshots).
    testImplementation(project(":tools:screenshot-kit"))
    // AboutNoticesTest cross-checks OpenSourceNotices against the :feature:map source registries.
    testImplementation(project(":feature:map"))
    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.roborazzi.junit.rule)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
}
