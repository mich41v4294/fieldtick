package app.fieldtick.designsystem

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/** Border (3:1) and label (4.5:1) of buttons on every coloured container, light and dark. */
class FtButtonDefaultsContrastTest {
    private fun containers(s: ColorScheme): Map<String, Pair<Color, Color>> = mapOf(
        "primary" to (s.primaryContainer to s.onPrimaryContainer),
        "secondary" to (s.secondaryContainer to s.onSecondaryContainer),
        "tertiary" to (s.tertiaryContainer to s.onTertiaryContainer),
        "error" to (s.errorContainer to s.onErrorContainer),
        "surfaceHigh" to (s.surfaceContainerHigh to s.onSurface),
    )

    private fun check(name: String, s: ColorScheme) {
        for ((cn, p) in containers(s)) {
            val (container, onContainer) = p
            // Plain outline (what the stock OutlinedButton uses) is what failed; the helper must not.
            val plain = FtButtonDefaults.accessibleOn(container, listOf(onContainer), onContainer)
            assertWithMessage("$name $cn border").that(FtButtonDefaults.contrastRatio(container, plain)).isAtLeast(FtButtonDefaults.MIN_BORDER_RATIO)
            assertWithMessage("$name $cn label").that(FtButtonDefaults.contrastRatio(container, plain)).isAtLeast(FtButtonDefaults.MIN_LABEL_RATIO)
            // Destructive accent: error colour when it is legible, otherwise the container's own on-colour.
            val destructive = FtButtonDefaults.accessibleOn(container, listOf(s.error, s.onErrorContainer), onContainer)
            assertWithMessage("$name $cn destructive").that(FtButtonDefaults.contrastRatio(container, destructive)).isAtLeast(FtButtonDefaults.MIN_LABEL_RATIO)
            // Filled: label (container colour) on fill (on-colour).
            assertWithMessage("$name $cn filled").that(FtButtonDefaults.contrastRatio(onContainer, container)).isAtLeast(FtButtonDefaults.MIN_LABEL_RATIO)
        }
    }

    @Test fun light() = check("light", FieldTickPalettes.light)
    @Test fun dark() = check("dark", FieldTickPalettes.dark)

    @Test fun theStockOutlineIsTooWeakOnAGreenContainerInDarkMode() {
        val s = FieldTickPalettes.dark
        // Documents the bug: outline on primaryContainer is below 3:1, which is why the helper exists.
        assertWithMessage("stock outline on primaryContainer")
            .that(FtButtonDefaults.contrastRatio(s.primaryContainer, s.outline)).isLessThan(FtButtonDefaults.MIN_BORDER_RATIO)
    }
}
