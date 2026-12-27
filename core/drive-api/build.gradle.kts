import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
}

/*
 * The Google Drive backup *contract* (DriveBackup, its states and schedule): plain types with no Google,
 * OAuth, AppAuth or network dependency. The implementation lives in :core:drive, which only builds that
 * ship Drive sync (-Pfieldtick.driveSync=true) put on the classpath.
 */
android {
    namespace = "app.fieldtick.drive.api"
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

dependencies {
    api(project(":core:data"))
    api(libs.kotlinx.coroutines.android)
}
