import org.jetbrains.kotlin.gradle.dsl.JvmTarget

/** Generates and checks every generated documentation region (detectors, import caps, Room schema, versions, module graph, permissions, driver index). See CONTRIBUTING.md. */
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    implementation(libs.kotlinx.serialization.json)
    // docs/SETTINGS.md is rendered from the settings registry itself, so it cannot drift from the code.
    implementation(project(":core:model"))

    testImplementation(libs.junit)
    testImplementation(libs.truth)
}

/** Source files the generators read; keeps the tasks' inputs honest without making them cacheable. */
val docSources = rootProject.fileTree(rootProject.projectDir) {
    include(
        "core/**/*driver-metadata.json",
        "core/data/schemas/**/*.json",
        "feature/importer/src/main/**/SafeIngestion.kt",
        "core/export/src/main/**/GpxReader.kt",
        "app/src/main/**/CustomLayerLoader.kt",
        "gradle/libs.versions.toml",
        "gradle/wrapper/gradle-wrapper.properties",
        "settings.gradle.kts",
        "**/build.gradle.kts",
        ".github/actions/setup-build/action.yml",
        "docs/permissions.rationale.json",
        "**/res/values/strings*.xml",
    )
    exclude("**/build/**", "**/.gradle/**")
}
val fullDocs = providers.gradleProperty("docs.full").isPresent

fun TaskContainer.registerDocsTask(name: String, desc: String, check: Boolean) = register<JavaExec>(name) {
    group = "documentation"
    description = desc
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("app.fieldtick.readme.detectors.MainKt")
    args(buildList {
        add(rootProject.projectDir.absolutePath)
        if (check) add("--check")
        if (fullDocs) add("--full")
    })
    dependsOn(named("classes"))
    inputs.files(docSources)
    // A manually edited or stale document must be repaired/detected even when no source changed.
    outputs.upToDateWhen { false }
}

tasks.registerDocsTask(
    "generateDocs",
    "Rebuilds every generated region of the docs (add -Pdocs.full for the manifest-based permissions table).",
    check = false,
)
tasks.registerDocsTask(
    "checkDocs",
    "Fails when any generated region of the docs is stale (add -Pdocs.full for the permissions table).",
    check = true,
)
