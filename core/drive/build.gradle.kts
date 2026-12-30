import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
}

/*
 * Google OAuth client id for Drive backup (Android- or iOS-type client, no secret).
 * Set it with `-PfieldtickDriveClientId=…` or `fieldtick.drive.clientId=…` in local.properties
 * (see res/raw/drive_setup_guide.md). Empty = Drive backup reports NotConfigured; the build still works.
 */
val driveClientId: String = providers.gradleProperty("fieldtickDriveClientId").orNull?.trim()
    ?: rootProject.file("local.properties").takeIf { it.isFile }?.let { f ->
        Properties().apply { f.inputStream().use { load(it) } }.getProperty("fieldtick.drive.clientId")?.trim()
    }
    ?: ""

/** Google requires the reversed client id as the custom redirect scheme for installed-app clients. */
val driveRedirectScheme: String = driveClientId.removeSuffix(".apps.googleusercontent.com")
    .takeIf { driveClientId.endsWith(".apps.googleusercontent.com") && it.matches(Regex("[A-Za-z0-9-]+")) }
    ?.let { "com.googleusercontent.apps.$it" }
    ?: "app.fieldtick.drive.unconfigured"

android {
    namespace = "app.fieldtick.drive"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        minSdk = 31
        consumerProguardFiles("consumer-rules.pro")
        resValue("string", "fieldtick_drive_client_id", driveClientId)
        // Our manifest replaces AppAuth's RedirectUriReceiverActivity entry with one using this scheme, so
        // the app module needs no `appAuthRedirectScheme` placeholder. The AppAuth placeholder is still
        // defined for this module's own (unit-test) manifest merge.
        manifestPlaceholders["appAuthRedirectScheme"] = driveRedirectScheme
        manifestPlaceholders["fieldtickDriveRedirectScheme"] = driveRedirectScheme
    }
    buildFeatures { resValues = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            isReturnDefaultValues = false
        }
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    implementation(project(":core:android"))
    api(project(":core:drive-api"))
    implementation(project(":core:codec"))
    implementation(project(":core:json"))
    implementation(project(":core:data"))
    implementation(project(":core:prefs"))
    testImplementation(testFixtures(project(":core:prefs")))
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)
    implementation(project(":core:net"))
    implementation(project(":core:appinfo"))
    implementation(libs.kotlinx.serialization.json)
    api(libs.appauth)
    api(libs.androidx.work.runtime.ktx)

    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.work.testing)
}
