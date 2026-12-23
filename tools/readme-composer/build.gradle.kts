import org.jetbrains.kotlin.gradle.dsl.JvmTarget

/**
 * Turns the raw README screenshots (rendered by the `*ReadmeShots` Robolectric tests) into the
 * framed, downscaled PNGs under docs/screenshots/readme/. Pure JVM (java.awt + ImageIO), no text
 * rendering, so the output depends only on the input pixels.
 *
 * `./gradlew readmeScreenshots` records the suite and composes the images.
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
    testImplementation(libs.junit)
    testImplementation(libs.truth)
}

/** Modules with `*ReadmeShots` tests (see the root build script for the test filter). */
val readmeShotModules = listOf(
    ":app",
    ":wear",
    ":feature:live",
    ":feature:spectrum",
    ":feature:sessions",
    ":feature:settings",
    ":feature:detectorinfo",
)

val rawDir = rootProject.layout.buildDirectory.dir("readme-screenshots/raw")
val outDir = rootProject.layout.projectDirectory.dir("docs/screenshots/readme")

tasks.register<JavaExec>("readmeScreenshots") {
    group = "documentation"
    description = "Records the README screenshot suite and writes the framed images to docs/screenshots/readme/."
    dependsOn(readmeShotModules.map { "$it:testDebugUnitTest" })
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("app.fieldtick.readme.ComposerKt")
    jvmArgs("-Djava.awt.headless=true")
    args(rawDir.get().asFile.absolutePath, outDir.asFile.absolutePath)
    inputs.dir(rawDir)
    outputs.dir(outDir)
}
