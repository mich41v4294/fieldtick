import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    api(project(":core:detector"))
    api(libs.okhttp)
    implementation(project(":core:net"))
    implementation(libs.kotlinx.serialization.json)

    testImplementation(project(":core:detector-testkit"))
    testImplementation(project(":core:detector-kc761"))
    testImplementation(libs.okhttp.mockwebserver)
}
