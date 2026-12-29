package app.fieldtick.lint

import com.android.tools.lint.checks.infrastructure.TestFiles.kotlin
import com.android.tools.lint.checks.infrastructure.TestLintTask.lint
import org.junit.Test

class DirectSharedPreferencesDetectorTest {
    private fun check(path: String, source: String) =
        lint().files(Stubs.context, Stubs.contextWrapper, kotlin(path, source).indented()).issues(DirectSharedPreferencesDetector.ISSUE).allowMissingSdk().run()

    private val caller = """
        package test
        import android.content.Context
        import android.content.ContextWrapper

        fun open(context: Context, wrapper: ContextWrapper) {
            context.getSharedPreferences("a", Context.MODE_PRIVATE)
            wrapper.getSharedPreferences("b", 0)
        }
    """

    @Test
    fun directCallOutsideCorePrefsIsAnError() {
        check("src/test/Caller.kt", caller).expectErrorCount(2).expectContains("PrefsFiles")
    }

    @Test
    fun corePrefsMayCallIt() {
        check("core/prefs/src/main/kotlin/test/Caller.kt", caller).expectClean()
    }

    @Test
    fun otherMethodWithTheSameNameIsFine() {
        check(
            "src/test/Other.kt",
            """
            package test

            class Holder { fun getSharedPreferences(name: String) = name }

            fun use(h: Holder) = h.getSharedPreferences("x")
            """,
        ).expectClean()
    }
}
