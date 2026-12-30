import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "app.fieldtick.audiopulse.android"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig { minSdk = 31 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions {
        unitTests {
            isReturnDefaultValues = true
            all { it.maxHeapSize = "1g" }
        }
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

// Audio input as a detector: AudioRecord capture, input-device selection, and the "audio-input"
// DetectorDriver. The driver itself is platform-free (it reads a PcmSource), so its tests, including
// the conformance kit, run on the JVM with a synthetic source.
dependencies {
    implementation(project(":core:android"))
    api(project(":core:audiopulse"))
    api(project(":core:detector"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(project(":core:detector-testkit"))
}
