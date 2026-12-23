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

dependencies {
    api(project(":core:model"))
    testImplementation(libs.junit)
    testImplementation(libs.truth)
}

// Optional external validation inputs (never required; tests that need them are skipped):
//   -Pfieldtick.realExports=<dir with real .rctrk / spectrum .xml exports>
//   -Pfieldtick.n42Xsd=<path to n42.xsd>   -Pfieldtick.gpxXsd=<path to gpx.xsd>
//   -Pfieldtick.sampleOut=<dir to write sample outputs to, for xmllint/SpecUtils checks>
tasks.withType<Test>().configureEach {
    listOf("fieldtick.realExports", "fieldtick.n42Xsd", "fieldtick.gpxXsd", "fieldtick.sampleOut").forEach { key ->
        providers.gradleProperty(key).orNull?.let { systemProperty(key, it) }
    }
}
