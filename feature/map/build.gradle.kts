import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "app.fieldtick.map"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        minSdk = 31
        consumerProguardFiles("consumer-rules.pro")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
    testOptions { unitTests.isReturnDefaultValues = true }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    implementation(project(":core:android"))
    api(project(":core:model"))
    implementation(project(":core:codec"))
    implementation(project(":core:json"))
    // MapCameraStore takes a KeyValueStore in its public constructor.
    api(project(":core:prefs"))
    // Spatial index of big custom layers (pure JVM); the map only needs its read side.
    api(project(":core:export"))
    implementation(project(":core:designsystem"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.kotlinx.coroutines.android)

    // Map rendering + offline database (MapLibre Native, BSD-2). Pinned to the stable 13.x line;
    // the "*-globe" artifacts on Maven Central are pre-releases.
    implementation(libs.maplibre.android.sdk)
    // MapLibre declares OkHttp as runtime-only; we need it at compile time for the custom
    // User-Agent / proxy interceptor (same version MapLibre ships with).
    implementation(libs.okhttp)
    implementation(project(":core:net"))
    // JSON tree API only (no compiler plugin) for style rewriting; pure Kotlin so it is unit-testable.
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
}
