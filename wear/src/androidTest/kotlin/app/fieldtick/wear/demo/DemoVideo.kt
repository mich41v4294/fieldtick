package app.fieldtick.wear.demo

/**
 * Marks an instrumented test as a Google Play foreground-service declaration video (see tools/fgs-videos).
 * Not a regression test: select with `-e annotation app.fieldtick.wear.demo.DemoVideo`.
 */
@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS)
annotation class DemoVideo
