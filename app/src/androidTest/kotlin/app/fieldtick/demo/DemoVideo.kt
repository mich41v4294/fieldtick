package app.fieldtick.demo

/**
 * Marks an instrumented test as a Google Play foreground-service declaration video. These are paced walk-throughs
 * of a real user journey, recorded by tools/fgs-videos/record.sh (locally or in .github/workflows/fgs-videos.yml);
 * they are not regression tests and must not be part of a normal instrumented test run.
 * Select them with `-e annotation app.fieldtick.demo.DemoVideo`.
 */
@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS)
annotation class DemoVideo
