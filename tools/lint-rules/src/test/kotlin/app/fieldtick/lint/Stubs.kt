package app.fieldtick.lint

import com.android.tools.lint.checks.infrastructure.TestFile
import com.android.tools.lint.checks.infrastructure.TestFiles.java
import com.android.tools.lint.checks.infrastructure.TestFiles.kotlin

/** Minimal stand-ins for the libraries the checks recognise, so the tests need neither an Android SDK nor Compose. */
object Stubs {
    val composable: TestFile = kotlin(
        """
        package androidx.compose.runtime

        @Target(AnnotationTarget.FUNCTION, AnnotationTarget.TYPE, AnnotationTarget.VALUE_PARAMETER)
        annotation class Composable
        """,
    ).indented()

    val toast: TestFile = java(
        """
        package android.widget;

        public class Toast {
            public static final int LENGTH_SHORT = 0;
            public static Toast makeText(Object context, CharSequence text, int duration) { return null; }
            public void show() {}
        }
        """,
    ).indented()

    val context: TestFile = java(
        """
        package android.content;

        public class Context {
            public static final int MODE_PRIVATE = 0;
            public Object getSharedPreferences(String name, int mode) { return null; }
        }
        """,
    ).indented()

    val contextWrapper: TestFile = java(
        """
        package android.content;

        public class ContextWrapper extends Context {
            @Override public Object getSharedPreferences(String name, int mode) { return null; }
        }
        """,
    ).indented()

    val material3: TestFile = kotlin(
        """
        package androidx.compose.material3

        import androidx.compose.runtime.Composable

        @Composable
        fun AlertDialog(onDismissRequest: () -> Unit, confirmButton: @Composable () -> Unit) {}

        @Composable
        fun ModalBottomSheet(onDismissRequest: () -> Unit, content: @Composable () -> Unit) {}
        """,
    ).indented()

    val app: TestFile = kotlin(
        """
        package app.fieldtick

        class AppGraph { val state: Int = 0 }

        class FieldTickApp {
            val graph: AppGraph = AppGraph()
        }

        class Context
        val Context.app: FieldTickApp get() = FieldTickApp()
        """,
    ).indented()
}
