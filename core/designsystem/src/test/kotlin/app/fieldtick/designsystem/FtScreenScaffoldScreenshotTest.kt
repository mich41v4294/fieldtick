package app.fieldtick.designsystem

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.fillMaxSize
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@Composable
private fun Scene(behavior: FtBarBehavior, maxWidth: Dp = Dp.Unspecified, footer: Boolean = false) {
    FtScreenScaffold(
        title = "Nastavení zobrazení a hlasitosti",
        subtitle = "12 záznamů",
        onBack = {},
        barSize = FtBarSize.Large,
        barBehavior = behavior,
        titleMaxLines = 2,
        contentMaxWidth = maxWidth,
        actions = { IconButton(onClick = {}) { Icon(Icons.Rounded.MoreVert, "Více") } },
        topBarFooter = { if (footer) Text("Karty: Záznamy | Nálezy", Modifier) },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding())) {
            items((1..12).toList()) { ListItem(headlineContent = { Text("Řádek $it") }, supportingContent = { Text("Popis řádku, který je delší než šířka telefonu, aby se zalomil") }) }
        }
    }
}

/** 360 dp phone: collapsing, pinned and enter-always bars, the footer slot, large fonts and dark theme (matrix). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = ScreenshotMatrix.QUALIFIERS)
class FtScreenScaffoldScreenshotTest {
    @get:Rule val rule = createComposeRule()
    private val matrix = ScreenshotMatrix.variants(languages = listOf("cs"), fontScales = listOf(1.0f, 2.0f))

    @Test fun collapsing() = ScreenshotMatrix.capture(rule, "scaffold_collapsing", matrix) { Scene(FtBarBehavior.Collapsing) }
    @Test fun pinned() = ScreenshotMatrix.capture(rule, "scaffold_pinned", matrix) { Scene(FtBarBehavior.Pinned) }
    @Test fun enter_always() = ScreenshotMatrix.capture(rule, "scaffold_enter_always", matrix) { Scene(FtBarBehavior.EnterAlways) }
    @Test fun footer() = ScreenshotMatrix.capture(rule, "scaffold_footer", matrix) { Scene(FtBarBehavior.Collapsing, footer = true) }
}

/** Tablet width: the body is a centred column of [FtScreenScaffold]`contentMaxWidth` instead of stretching across the window. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w840dp-h900dp-xhdpi")
class FtScreenScaffoldTabletScreenshotTest {
    @get:Rule val rule = createComposeRule()
    private val matrix = ScreenshotMatrix.variants(languages = listOf("cs"), fontScales = listOf(1.0f), dark = listOf(false, true))

    @Test fun max_width() = ScreenshotMatrix.capture(rule, "scaffold_tablet_max_width", matrix) { Scene(FtBarBehavior.Collapsing, maxWidth = 480.dp) }
}
