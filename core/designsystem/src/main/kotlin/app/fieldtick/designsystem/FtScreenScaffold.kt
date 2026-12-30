@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.designsystem

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MediumFlexibleTopAppBar
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp

/** How tall the collapsing title area is. Landscape phones always fall back to a pinned small bar. */
enum class FtBarSize { Medium, Large }

/** How the top app bar reacts to scrolling the body. */
enum class FtBarBehavior {
    /** The title area collapses while scrolling down and expands at the top (the default; small pinned bar on landscape phones). */
    Collapsing,

    /** A small bar that always stays visible: for screens whose body scrolls on its own or is a chart (no collapsing area). */
    Pinned,

    /** A small bar that slides away when scrolling down and returns on any scroll up: long reading lists. */
    EnterAlways,
}

/** The standard back arrow of a top app bar, with the one shared "Back" label (override it only for a differently named close action). */
@Composable
fun FtBackButton(onClick: () -> Unit, modifier: Modifier = Modifier, contentDescription: String = stringResource(R.string.ft_ds_back)) {
    IconButton(onClick = onClick, modifier = modifier) {
        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = contentDescription)
    }
}

/**
 * The standard screen frame: an expressive flexible top app bar that collapses on scroll, a
 * snackbar host slot, optional FAB / bottom bar, and insets that include the keyboard so fields
 * are never covered. Lay the body out with the [PaddingValues] it receives (apply them as content
 * padding of the scrolling container, not as outer padding, so content scrolls under the bars).
 *
 * @param onBack null for top-level screens (no navigation icon).
 * @param navigationIcon replaces the back arrow (a "cancel selection" cross); null keeps the [onBack] behaviour.
 * @param barBehavior see [FtBarBehavior]; [barSize] only applies to [FtBarBehavior.Collapsing]. A small bar (pinned, enter-always,
 *  or any bar on a landscape phone) stacks the [subtitle] under the title.
 * @param topBarFooter content shown directly under the bar and moving with it (a tab row).
 * @param contentMaxWidth centres the body in a column of at most this width (tablets, unfolded phones, landscape);
 *  [Dp.Unspecified] fills the window.
 */
@Composable
fun FtScreenScaffold(
    title: String,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    subtitle: String? = null,
    barSize: FtBarSize = FtBarSize.Medium,
    barBehavior: FtBarBehavior = FtBarBehavior.Collapsing,
    navigationIcon: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    snackbarHost: @Composable () -> Unit = {},
    floatingActionButton: @Composable () -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
    topBarFooter: @Composable () -> Unit = {},
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    contentMaxWidth: Dp = Dp.Unspecified,
    /** Lines the title may take before it ends in "…" (screens titled with a user-chosen name use 2); TalkBack reads it whole. */
    titleMaxLines: Int = 1,
    content: @Composable (PaddingValues) -> Unit,
) {
    // Landscape phones: a large collapsing bar would eat most of the height.
    val compactHeight = LocalConfiguration.current.screenHeightDp < 480
    val smallBar = compactHeight || barBehavior != FtBarBehavior.Collapsing
    val scroll = when {
        barBehavior == FtBarBehavior.EnterAlways -> TopAppBarDefaults.enterAlwaysScrollBehavior()
        smallBar -> TopAppBarDefaults.pinnedScrollBehavior()
        else -> TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    }
    val barColors = TopAppBarDefaults.topAppBarColors(containerColor = containerColor, scrolledContainerColor = containerColor)
    val lines = if (compactHeight) 1 else titleMaxLines
    val titleContent: @Composable () -> Unit = {
        Text(title, maxLines = lines, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading(); if (lines > 1) contentDescription = title })
    }
    val subtitleContent: (@Composable () -> Unit)? = subtitle?.let { { Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis) } }
    // A small bar has no subtitle slot: it stacks the subtitle under the title in one row of text.
    val smallTitleContent: @Composable () -> Unit = if (subtitle == null) titleContent else {
        {
            Column {
                titleContent()
                Text(
                    subtitle, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
    val navigation: @Composable () -> Unit = navigationIcon ?: { if (onBack != null) FtBackButton(onBack) }
    Scaffold(
        modifier = modifier.nestedScroll(scroll.nestedScrollConnection),
        containerColor = containerColor,
        contentWindowInsets = WindowInsets.safeDrawing.union(WindowInsets.systemBars).union(WindowInsets.ime),
        topBar = {
            Column {
                when {
                    smallBar -> TopAppBar(
                        title = smallTitleContent, navigationIcon = navigation, actions = actions,
                        colors = barColors, scrollBehavior = scroll,
                    )
                    barSize == FtBarSize.Large -> LargeFlexibleTopAppBar(
                        title = titleContent, subtitle = subtitleContent, navigationIcon = navigation, actions = actions,
                        colors = barColors, scrollBehavior = scroll,
                    )
                    else -> MediumFlexibleTopAppBar(
                        title = titleContent, subtitle = subtitleContent, navigationIcon = navigation, actions = actions,
                        colors = barColors, scrollBehavior = scroll,
                    )
                }
                topBarFooter()
            }
        },
        snackbarHost = snackbarHost,
        floatingActionButton = floatingActionButton,
        bottomBar = bottomBar,
    ) { padding ->
        if (contentMaxWidth == Dp.Unspecified) content(padding)
        else Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Box(Modifier.widthIn(max = contentMaxWidth).fillMaxSize()) { content(padding) }
        }
    }
}
