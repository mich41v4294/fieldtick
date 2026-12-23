plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.room) apply false
    alias(libs.plugins.roborazzi) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}

// ---- Release signing ------------------------------------------------------------------------------
// Phone and watch must be signed with the same key (Wear Data Layer). Both modules read this one
// configuration: Gradle properties `fieldtick.signing.*` or the environment variables below (CI sets
// them from secrets, see docs/RELEASING.md). Without all four, release builds stay unsigned and
// nothing else changes. Never commit a keystore.
fun signingValue(property: String, env: String): String? =
    (providers.gradleProperty(property).orNull ?: providers.environmentVariable(env).orNull)?.takeIf { it.isNotBlank() }

val releaseSigning: Map<String, String>? = run {
    val values = mapOf(
        "storeFile" to signingValue("fieldtick.signing.storeFile", "FIELDTICK_KEYSTORE_FILE"),
        "storePassword" to signingValue("fieldtick.signing.storePassword", "FIELDTICK_KEYSTORE_PASSWORD"),
        "keyAlias" to signingValue("fieldtick.signing.keyAlias", "FIELDTICK_KEY_ALIAS"),
        "keyPassword" to signingValue("fieldtick.signing.keyPassword", "FIELDTICK_KEY_PASSWORD"),
    )
    if (values.values.all { it != null }) values.mapValues { it.value!! } else null
}
extra["fieldtickReleaseSigning"] = releaseSigning

// ---- README screenshot suite -------------------------------------------------------------------
// `*ReadmeShots` test classes render the curated README screens. They are skipped by every normal
// test run (`./gradlew build` stays fast) and are the only tests run when `readmeScreenshots` is
// requested (tools/readme-composer). Raw PNGs go to build/readme-screenshots/raw/<module>/, declared
// as a test-task output so a build-cache hit restores them instead of silently writing nothing.
// `-Pfieldtick.readmeShots` switches a single module's test task to the suite as well, e.g.
// `./gradlew :feature:live:testDebugUnitTest -Pfieldtick.readmeShots`.
val readmeShotsRequested = gradle.startParameter.taskNames.any { it.substringAfterLast(':') == "readmeScreenshots" } ||
    providers.gradleProperty("fieldtick.readmeShots").isPresent
subprojects {
    val rawDir = rootProject.layout.buildDirectory.dir("readme-screenshots/raw/" + path.trim(':').replace(':', '-'))
    tasks.withType<Test>().configureEach {
        if (readmeShotsRequested) {
            filter {
                includeTestsMatching("*ReadmeShots")
                isFailOnNoMatchingTests = false
            }
            systemProperty("fieldtick.readme.out", rawDir.get().asFile.absolutePath)
            outputs.dir(rawDir)
            // Start clean, so a shot that moved to another module never lingers here as a duplicate.
            doFirst { rawDir.get().asFile.deleteRecursively() }
        } else {
            filter { excludeTestsMatching("*ReadmeShots") }
        }
    }
}
