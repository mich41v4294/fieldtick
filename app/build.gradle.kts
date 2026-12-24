import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.roborazzi)
}

android {
    namespace = "app.fieldtick"
    compileSdk { version = release(37) { minorApiLevel = 2 } }

    defaultConfig {
        // Phone and watch must share applicationId + signing key for the Wear Data Layer.
        applicationId = "app.fieldtick"
        minSdk = 31
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
    }

    // Release signing from the root build (same key for phone and watch); unsigned when not configured.
    @Suppress("UNCHECKED_CAST")
    val releaseSigning = rootProject.extra["fieldtickReleaseSigning"] as Map<String, String>?
    if (releaseSigning != null) {
        signingConfigs {
            create("release") {
                storeFile = rootProject.file(releaseSigning.getValue("storeFile"))
                storePassword = releaseSigning.getValue("storePassword")
                keyAlias = releaseSigning.getValue("keyAlias")
                keyPassword = releaseSigning.getValue("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfigs.findByName("release")?.let { signingConfig = it }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }

    packaging {
        resources {
            // HiveMQ MQTT client pulls Netty jars that each carry INDEX.LIST / versions metadata.
            excludes += setOf(
                "META-INF/INDEX.LIST",
                "META-INF/io.netty.versions.properties",
            )
        }
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    implementation(project(":core:model"))
    // RadiaCode byte protocol: only the driver uses it; tests drive its simulator directly.
    testImplementation(project(":core:protocol"))
    // Detector drivers (registry in AppGraph): one line per detector family.
    implementation(project(":core:detector"))
    implementation(project(":core:detector-radiacode"))
    implementation(project(":core:detector-scinticore"))
    implementation(project(":core:detector-raysid"))
    implementation(project(":core:detector-atom"))
    implementation(project(":core:detector-kc761"))
    implementation(project(":core:detector-bgeigie"))
    implementation(project(":core:detector-multigeiger"))
    implementation(project(":core:detector-radpro"))
    implementation(project(":core:detector-gqgmc"))
    implementation(project(":core:detector-linegeiger"))
    implementation(project(":core:detector-lan"))
    implementation(project(":core:audiopulse"))
    implementation(project(":core:audiopulse-android"))
    implementation(project(":feature:audiopulse"))
    implementation(project(":core:detector-opengamma"))
    implementation(project(":core:detector-shproto"))
    implementation(libs.usb.serial.android)
    implementation(project(":feature:detectorinfo"))
    implementation(project(":feature:importer"))
    implementation(project(":feature:linegeiger"))
    implementation(project(":core:signal"))
    implementation(project(":core:alarms"))
    implementation(project(":core:audio"))
    implementation(project(":core:data"))
    implementation(project(":core:location"))
    implementation(project(":core:wearbridge"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:export"))
    implementation(project(":core:drive"))
    implementation(project(":core:integration-schema"))
    implementation(project(":core:integration-mqtt"))
    implementation(project(":feature:map"))
    implementation(project(":feature:live"))
    implementation(project(":feature:settings"))
    implementation(project(":feature:sessions"))
    implementation(project(":feature:spectrum"))
    implementation(project(":feature:community"))
    implementation(project(":feature:zhava"))
    implementation(project(":feature:safecast"))
    // ---- records (sessions / finds / rocks / spectrum routes in app.fieldtick.ui.records) ----
    implementation(project(":core:export"))
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
    // ---- end records ----

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    // play-services pulls fragment 1.1 transitively; ActivityResult APIs need >= 1.3.
    implementation(libs.androidx.fragment)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material.icons.extended)
    implementation(libs.compose.material3.adaptive.navigation.suite)
    implementation(libs.navigation3.runtime)
    implementation(libs.navigation3.ui)
    implementation(libs.androidx.lifecycle.viewmodel.navigation3)
    implementation(libs.kotlinx.serialization.json)
    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.play.services)
    implementation(libs.play.services.wearable)
    // RemoteActivityHelper: opens the watch app at session start so its guard starts from the foreground.
    implementation(libs.wear.remote.interactions)

    // README screenshot suite (*ReadmeShots; run by ./gradlew readmeScreenshots).
    testImplementation(project(":tools:screenshot-kit"))
    testImplementation(project(":core:detector-testkit"))
    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.turbine)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.roborazzi.junit.rule)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.compose.ui.test.manifest)
}
