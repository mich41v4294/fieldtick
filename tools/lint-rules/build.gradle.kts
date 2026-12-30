import org.jetbrains.kotlin.gradle.dsl.JvmTarget

/**
 * FieldTick's custom Android Lint checks (docs/LINT_RULES.md). A plain JVM module: lint loads the jar through the
 * `Lint-Registry-v2` manifest entry. gradle/lint-rules.gradle.kts publishes it to every Android module with
 * `lintChecks(project(":tools:lint-rules"))`, so every `lintDebug` (CI included) runs the checks.
 */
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
    // Provided by the lint runtime; never bundled.
    compileOnly(libs.lint.api)
    compileOnly(libs.lint.checks)

    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.lint.core)
    testImplementation(libs.lint.checks)
    testImplementation(libs.lint.tests)
}

tasks.jar {
    manifest {
        attributes("Lint-Registry-v2" to "app.fieldtick.lint.FieldTickIssueRegistry")
    }
}
