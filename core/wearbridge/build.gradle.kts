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

// Google Play build (-Pfieldtick.playBuild=true): no APK transfer code at all. The Data Layer transfer
// (ApkAssembler/ApkPusher/ApkTransfer) is only compiled in sideload builds; see the root build file.
val playBuild = rootProject.extra["fieldtickPlayBuild"] as Boolean
if (!playBuild) {
    sourceSets {
        main { kotlin.srcDir("src/sideload/kotlin") }
        test { kotlin.srcDir("src/sideloadTest/kotlin") }
    }
}

dependencies {
    api(project(":core:model"))
    implementation(libs.kotlinx.coroutines.core)
    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.kotlinx.coroutines.test)
}
