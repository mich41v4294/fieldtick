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

// Platform-independent audio logic (synth, phrases, scheduling), shared by the phone (:core:audio) and the
// watch (:wear). Pure JVM: no Android APIs, so the watch (minSdk 30) can use it without :core:audio.
dependencies {
    api(project(":core:model"))
    testImplementation(libs.junit)
    testImplementation(libs.truth)
}

// I18nResourcesTest checks the string resources of every module (missing cs/sk translations, placeholders,
// plural categories, no-break spaces). Hand it the resource folders and declare them as inputs, so the test
// re-runs when any strings file changes.
val stringResourceDirs = rootProject.allprojects.map { it.projectDir.resolve("src/main/res") }.filter { it.isDirectory }
tasks.withType<Test>().configureEach {
    systemProperty("fieldtick.resDirs", stringResourceDirs.joinToString(File.pathSeparator) { it.absolutePath })
    systemProperty("fieldtick.rootDir", rootDir.absolutePath)
    inputs.files(stringResourceDirs.map { dir -> fileTree(dir) { include("values*/strings*.xml") } })
        .withPropertyName("stringResources")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}
