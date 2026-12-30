import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}

/*
 * Elevation data for the sweep planner: national DEM services, worldwide terrain tiles, the decoders for what they return
 * (GeoTIFF, raw BIL, Terrarium PNG) and the per-area cache that makes a plan made at home usable in the field. Plain JVM:
 * the only dependency besides the model is OkHttp; PNG and TIFF are decoded here because javax.imageio does not exist on Android.
 */
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    api(project(":core:model"))
    implementation(project(":core:codec"))
    implementation(libs.okhttp)
    implementation(project(":core:net"))
    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.okhttp.mockwebserver)
}
