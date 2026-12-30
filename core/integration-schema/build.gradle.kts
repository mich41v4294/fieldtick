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
    // Pure-Kotlin leaf: the shared privacy grid snap (also used by core:export).
    api(project(":core:geo"))
    implementation(project(":core:codec"))
    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.json.schema.validator)
}

tasks.withType<Test>().configureEach {
    // The contract tests read the published schema and the frozen fixtures from docs/ (no copy that could drift).
    systemProperty("fieldtick.integrationDocs", rootProject.file("docs/integrations").absolutePath)
    // Set -Pfieldtick.updateFixtures=true to rewrite fixtures ONLY when adding a new one (frozen otherwise).
    providers.gradleProperty("fieldtick.updateFixtures").orNull?.let { systemProperty("fieldtick.updateFixtures", it) }
}
