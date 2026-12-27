@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.designsystem

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.systemBars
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow

/** How tall the collapsing title area is. Landscape phones always fall back to a pinned small bar. */
enum class FtBarSize { Medium, Large }

/**
 * The standard screen frame: an expressive flexible top app bar that collapses on scroll, a
 * snackbar host slot, optional FAB / bottom bar, and insets that include the keyboard so fields
 * are never covered. Lay the body out with the [PaddingValues] it receives (apply them as content
 * padding of the scrolling container, not as outer padding, so content scrolls under the bars).
 *
 * @param onBack null for top-level screens (no navigation icon).
 */
@Composable
fun FtScreenScaffold(
    title: String,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    subtitle: String? = null,
    barSize: FtBarSize = FtBarSize.Medium,
    actions: @Composable RowScope.() -> Unit = {},
    snackbarHost: @Composable () -> Unit = {},
    floatingActionButton: @Composable () -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    /** Lines the title may take before it ends in "…" (screens titled with a user-chosen name use 2); TalkBack reads it whole. */
    titleMaxLines: Int = 1,
    content: @Composable (PaddingValues) -> Unit,
) {
    // Landscape phones: a large collapsing bar would eat most of the height.
    val compactHeight = LocalConfiguration.current.screenHeightDp < 480
    val scroll = if (compactHeight) TopAppBarDefaults.pinnedScrollBehavior() else TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val barColors = TopAppBarDefaults.topAppBarColors(containerColor = containerColor, scrolledContainerColor = containerColor)
    val titleContent: @Composable () -> Unit = {
        Text(title, maxLines = titleMaxLines, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading(); if (titleMaxLines > 1) contentDescription = title })
    }
    val subtitleContent: (@Composable () -> Unit)? = subtitle?.let { { Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis) } }
    val navigation: @Composable () -> Unit = {
        if (onBack != null) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.ft_ds_back))
            }
        }
    }
    Scaffold(
        modifier = modifier.nestedScroll(scroll.nestedScrollConnection),
        containerColor = containerColor,
        contentWindowInsets = WindowInsets.safeDrawing.union(WindowInsets.systemBars).union(WindowInsets.ime),
        topBar = {
            when {
                compactHeight -> TopAppBar(
                    title = titleContent, navigationIcon = navigation, actions = actions,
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
        },
        snackbarHost = snackbarHost,
        floatingActionButton = floatingActionButton,
        bottomBar = bottomBar,
        content = content,
    )
}
