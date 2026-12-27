package app.fieldtick.smoke

/**
 * Marks an instrumented smoke test (runs in CI via .github/workflows/smoke.yml and locally with
 * `am instrument -w -e annotation app.fieldtick.smoke.Smoke ...`). Kept apart from the @DemoVideo journeys.
 */
@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
annotation class Smoke
