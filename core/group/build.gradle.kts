import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    `java-test-fixtures`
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
    // Public: group.ByteReader extends the codec reader, and Hex is used by group clients.
    api(project(":core:codec"))
    implementation(project(":core:geo"))
    api(project(":core:spake2"))
    api(libs.kotlinx.coroutines.core)

    testFixturesApi(project(":core:codec"))
    testFixturesApi(libs.kotlinx.coroutines.test)
    testFixturesApi(libs.kotlinx.coroutines.core)
    testFixturesApi(libs.junit)
    testFixturesApi(libs.truth)

    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
}

tasks.withType<Test>().configureEach {
    // -Dgroup.sim.seeds=2000 for the nightly size of the property tests
    System.getProperty("group.sim.seeds")?.let { systemProperty("group.sim.seeds", it) }
    System.getProperty("group.sim.only")?.let { systemProperty("group.sim.only", it) }
    // -Dgroup.sim.from=K -Dgroup.sim.threads=T: run a slice of seeds, several at a time
    for (p in listOf("group.sim.from", "group.sim.threads", "group.sim.mixedSeeds", "group.sim.ownHintDial", "group.sim.lenient")) System.getProperty(p)?.let { systemProperty(p, it) }
    maxHeapSize = "2g"
}
