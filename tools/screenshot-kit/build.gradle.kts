import org.jetbrains.kotlin.gradle.dsl.JvmTarget

/**
 * Test-only helpers for the README screenshot suite (`*ReadmeShots` tests in the feature modules):
 * pinned clock/zone/locale, the app theme, a phone status bar + navigation bar around a screen, and
 * the PNG writer. Used only as a `testImplementation` dependency; never shipped in an APK.
 */
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "app.fieldtick.screenshotkit"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig { minSdk = 31 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    api(project(":core:designsystem"))
    api(project(":core:model"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.extended)
    implementation(libs.androidx.core.ktx)
    // Provided by the consuming test classpaths.
    compileOnly(libs.compose.ui.test.junit4)
    compileOnly(libs.robolectric)
}
