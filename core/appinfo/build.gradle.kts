import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
}

/*
 * What the app knows about itself (version name and code, build type) and the one User-Agent it sends to third parties.
 * Tiny on purpose: the phone app, the watch app and the library modules all read the installed package through it.
 */
android {
    namespace = "app.fieldtick.appinfo"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    // The watch app has minSdk 30.
    defaultConfig { minSdk = 30 }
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
    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}
