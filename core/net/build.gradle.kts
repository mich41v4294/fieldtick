import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}

/*
 * How the app talks to third-party servers: one shared OkHttp base client (one connection pool) with derived per-service
 * clients, the User-Agent interceptor, and the pacing (request spacing, in-flight cap, back-off) every polite client uses.
 * Plain JVM; the only dependency is OkHttp.
 */
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    api(libs.okhttp)
    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.okhttp.mockwebserver)
}
