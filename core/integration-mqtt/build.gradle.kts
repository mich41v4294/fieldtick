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
    api(project(":core:integration-schema"))
    api(libs.kotlinx.coroutines.core)
    implementation(libs.hivemq.mqtt.client)

    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.hivemq.ce.embedded)
    testImplementation(libs.bouncycastle.pkix)
    testImplementation(libs.json.schema.validator)
}

tasks.withType<Test>().configureEach {
    // Golden discovery payloads live next to the published schema.
    systemProperty("fieldtick.integrationDocs", rootProject.file("docs/integrations").absolutePath)
    maxHeapSize = "1g"
}
