# Extra keep rules for testing the shrunk release build with the instrumented smoke suite ONLY: applied when
# -Pfieldtick.releaseTest=true (docs/RELEASING.md, "Testing the shrunk release build"), never in a published build.
#
# The instrumentation APK (androidx.test runner, UiAutomator, the Accessibility Test Framework) does not carry the
# libraries the app already has; it uses the app's copies at run time. R8 removes from the app what the app itself
# does not use, so without these rules the runner fails at start with NoClassDefFoundError (androidx.tracing.Trace)
# and the accessibility checks with missing androidx.core / Guava classes. Found by comparing the references of the
# test APK with the classes of the shrunk app. These rules only add library code; they never change what R8 keeps of
# app.fieldtick, which proguard-rules.pro keeps whole.
-keep class androidx.tracing.** { *; }
-keep class androidx.core.** { *; }
-keep class androidx.collection.** { *; }
-keep class androidx.concurrent.futures.** { *; }
-keep class androidx.appcompat.** { *; }
-keep class androidx.fragment.** { *; }
-keep class androidx.customview.** { *; }
-keep class androidx.viewpager.** { *; }
-keep class androidx.interpolator.** { *; }
-keep class com.google.common.** { *; }
-keep class kotlin.** { *; }
-keep class kotlinx.coroutines.** { *; }
