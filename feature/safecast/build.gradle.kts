import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "app.fieldtick.safecast"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig { minSdk = 31 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions { unitTests { isIncludeAndroidResources = true } }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    implementation(project(":feature:map"))
    // The shared community-source abstraction this source plugs into (HTTP politeness, cache, models, UI).
    api(project(":feature:community"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)
    // JSON tree API only (no compiler plugin).
    implementation(libs.kotlinx.serialization.json)
    implementation(project(":core:json"))

    testImplementation(project(":feature:community-testkit"))
    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
}
