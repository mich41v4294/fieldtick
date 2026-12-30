import org.jetbrains.kotlin.gradle.dsl.JvmTarget

/**
 * Developer tool: turns a FieldTick detector capture ZIP (docs/drivers/CAPTURE_FORMAT.md) into a driver module
 * skeleton. Usage:
 *
 *   ./gradlew :tools:capture-to-driver:generateDriver -Pcapture=path/to/capture.zip -Pname=ExampleEx100 [-Poutput=core/detector-example-ex100]
 *
 * The output is a starting point, not a finished driver. See docs/drivers/ADDING_A_DETECTOR.md.
 */
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    implementation(project(":core:capture"))
    implementation(project(":core:codec"))
    testImplementation(libs.junit)
    testImplementation(libs.truth)
}

tasks.register<JavaExec>("generateDriver") {
    group = "tools"
    description = "Generates a driver module skeleton from a capture ZIP (-Pcapture=<zip> -Pname=<Name> [-Poutput=<dir>])."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("app.fieldtick.tools.capture.MainKt")
    val capture = providers.gradleProperty("capture")
    val name = providers.gradleProperty("name")
    val output = providers.gradleProperty("output")
    argumentProviders.add(CommandLineArgumentProvider {
        buildList {
            add("--capture=" + capture.orNull.orEmpty())
            add("--name=" + name.orNull.orEmpty())
            output.orNull?.let { add("--output=$it") }
            add("--root=" + rootProject.projectDir.absolutePath)
        }
    })
}
