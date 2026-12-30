import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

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
    implementation(project(":core:codec"))
    // runCatchingCancellable for the suspend transport calls (tiny leaf, no coroutines dependency).
    implementation(project(":core:lang"))
    api(libs.kotlinx.coroutines.core)
    implementation(libs.hivemq.mqtt.client)

    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.hivemq.ce.embedded)
    testImplementation(libs.bouncycastle.pkix)
    testImplementation(libs.json.schema.validator)
}

// Tests only: the embedded HiveMQ CE broker needs Java 21 since 2026.6 (the build already runs on JDK 21, CONTRIBUTING.md).
// The library itself stays on Java 17.
tasks.named<JavaCompile>("compileTestJava") {
    sourceCompatibility = "21"
    targetCompatibility = "21"
}
tasks.named<KotlinCompile>("compileTestKotlin") {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_21) }
}
listOf("testCompileClasspath", "testRuntimeClasspath").forEach { name ->
    configurations.named(name) { attributes { attribute(TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 21) } }
}

tasks.withType<Test>().configureEach {
    // Golden discovery payloads live next to the published schema.
    systemProperty("fieldtick.integrationDocs", rootProject.file("docs/integrations").absolutePath)
    maxHeapSize = "1g"
}
