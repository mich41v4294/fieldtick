import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "app.fieldtick.community.testkit"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig { minSdk = 31 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

// Reusable CommunitySource contract tests: source modules add this as a testImplementation
// dependency and subclass CommunitySourceContract. JUnit/Truth/MockWebServer are API on purpose.
dependencies {
    api(project(":feature:community"))
    api(project(":feature:map"))
    api(testFixtures(project(":core:model")))
    api(libs.junit)
    api(libs.truth)
    api(libs.kotlinx.coroutines.test)
    api(libs.okhttp.mockwebserver)
}
