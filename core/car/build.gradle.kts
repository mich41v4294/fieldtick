import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

// The shared car-session core (docs/design/CAR_MODE.md): drive tracker, speed segments, road hotspots, voice-cue
// policy, driver-distraction lock, state machine and drive exports. Pure JVM: the phone's car screen (:app) and the
// Android Auto module both build on it, so it must not depend on :app or on Android.
dependencies {
    api(project(":core:model"))
    api(project(":core:export"))
    api(project(":core:audiologic"))
    api(libs.kotlinx.coroutines.core)
    testImplementation(libs.kxml2)
    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.kotlinx.coroutines.test)
}
