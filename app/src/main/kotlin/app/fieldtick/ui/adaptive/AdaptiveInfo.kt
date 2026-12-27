package app.fieldtick.ui.adaptive

import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfo
import androidx.compose.material3.adaptive.HingeInfo
import androidx.compose.material3.adaptive.WindowAdaptiveInfo
import androidx.compose.material3.adaptive.layout.PaneScaffoldDirective
import androidx.compose.material3.adaptive.layout.calculatePaneScaffoldDirective
import androidx.window.core.layout.WindowSizeClass
import androidx.window.core.layout.computeWindowSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalConfiguration

/**
 * Window size classes in Material 3's breakpoints (width): compact < 600 dp, medium 600-839, expanded 840-1199,
 * large 1200+. The phone is always compact in portrait; a foldable's inner screen is medium or expanded; tablets and
 * desktop-mode windows are expanded or large.
 */
enum class WidthClass {
    COMPACT, MEDIUM, EXPANDED, LARGE;

    companion object {
        fun of(widthDp: Int): WidthClass = when {
            widthDp >= 1200 -> LARGE
            widthDp >= 840 -> EXPANDED
            widthDp >= 600 -> MEDIUM
            else -> COMPACT
        }
    }
}

/** Window height in Material 3's breakpoints: compact < 480 dp (landscape phone), medium 480-899, expanded 900+. */
enum class HeightClass {
    COMPACT, MEDIUM, EXPANDED;

    companion object {
        fun of(heightDp: Int): HeightClass = when {
            heightDp >= 900 -> EXPANDED
            heightDp >= 480 -> MEDIUM
            else -> COMPACT
        }
    }
}

/**
 * Device posture. [TABLETOP]: a foldable half-open on a horizontal hinge (screen split top / bottom; the hinge is in
 * [AdaptiveInfo.hinge]). [BOOK]: half-open on a vertical hinge (left / right). Everything else, including a flat
 * foldable and a plain phone, is [FLAT].
 */
enum class Posture { FLAT, TABLETOP, BOOK }

/** The kind of navigation the shell shows (see [shellNavigation]). */
enum class ShellNavigation {
    /** Bottom bar: phones in portrait. */
    BAR,

    /** Navigation rail on the start edge: landscape phones, foldables, small tablets. */
    RAIL,

    /** Expanded (labelled) rail: large windows, so destinations read like a drawer. */
    WIDE_RAIL,
}

/**
 * What every screen may ask about the window, available app-wide as [LocalAdaptiveInfo]. Built from the window size
 * (dp) and the foldable hinge ([androidx.window.layout.WindowInfoTracker] via Material 3 adaptive).
 *
 * @property hinge the hinge's bounds in window pixels when the device is folded half-open ([posture] is TABLETOP or
 *   BOOK); null when flat or on a slab phone.
 */
@Immutable
data class AdaptiveInfo(
    val widthDp: Int,
    val heightDp: Int,
    val posture: Posture = Posture.FLAT,
    val hinge: Rect? = null,
) {
    val width: WidthClass get() = WidthClass.of(widthDp)
    val height: HeightClass get() = HeightClass.of(heightDp)

    val isCompact: Boolean get() = width == WidthClass.COMPACT
    val isTabletop: Boolean get() = posture == Posture.TABLETOP && hinge != null

    /**
     * Two panes (list + detail) side by side. Material 3 puts a list and its detail together from the expanded width
     * (840 dp), or one on each side of a vertical hinge; a half-open foldable in tabletop stays single pane.
     */
    val twoPane: Boolean get() = paneDirective().maxHorizontalPartitions >= 2

    /** Live and the map put the chart / panel next to the content (rather than under it) in this window. */
    val sideBySide: Boolean get() = width >= WidthClass.MEDIUM && widthDp >= heightDp * 0.9f && !isTabletop

    companion object {
        /** A phone in portrait (the default when nothing provides the info, e.g. a unit test). */
        val Phone = AdaptiveInfo(widthDp = 411, heightDp = 891)

    }
}

/**
 * The navigation the shell shows: a bar in compact width; a rail from medium; a labelled (expanded) rail from large
 * width when there is also room in height for it. A short window (landscape phone) keeps the narrow rail whatever its
 * width, so the labels do not take the little height and width the content needs.
 */
fun shellNavigation(info: AdaptiveInfo): ShellNavigation = when {
    info.width == WidthClass.COMPACT -> ShellNavigation.BAR
    info.width == WidthClass.LARGE && info.height != HeightClass.COMPACT -> ShellNavigation.WIDE_RAIL
    else -> ShellNavigation.RAIL
}

/**
 * The pane scaffold's layout rules for this window (how many panes side by side, spacing, the hinge to keep clear of).
 * One source for the list-detail scenes and for [AdaptiveInfo.twoPane], so a test can describe any window or posture.
 */
@OptIn(ExperimentalMaterial3AdaptiveApi::class)
fun AdaptiveInfo.paneDirective(): PaneScaffoldDirective {
    val hingeInfo = hinge?.let {
        HingeInfo(bounds = it, isFlat = false, isVertical = posture == Posture.BOOK, isSeparating = true, isOccluding = false)
    }
    val window = WindowAdaptiveInfo(
        WindowSizeClass.BREAKPOINTS_V1.computeWindowSizeClass(widthDp.toFloat(), heightDp.toFloat()),
        androidx.compose.material3.adaptive.Posture(isTabletop = posture == Posture.TABLETOP, hingeList = listOfNotNull(hingeInfo)),
    )
    val directive = calculatePaneScaffoldDirective(window)
    // Half-open on a table the screen is one half above and one below the hinge, not two columns: a list and its
    // detail stay on separate pages (the scaffold would otherwise put them side by side across the fold).
    return if (posture == Posture.TABLETOP) directive.copy(maxHorizontalPartitions = 1) else directive
}

/** The window's [AdaptiveInfo]; provided once at the root by [ProvideAdaptiveInfo]. */
val LocalAdaptiveInfo = compositionLocalOf { AdaptiveInfo.Phone }

/**
 * Provides [LocalAdaptiveInfo] from the live window: size from the configuration (so it follows resize, rotation, fold
 * and multi-window) and the hinge / posture from the Jetpack WindowManager through Material 3 adaptive.
 */
@OptIn(ExperimentalMaterial3AdaptiveApi::class)
@Composable
fun ProvideAdaptiveInfo(content: @Composable () -> Unit) {
    val config = LocalConfiguration.current
    val window = currentWindowAdaptiveInfo()
    val info = remember(config.screenWidthDp, config.screenHeightDp, window.windowPosture) {
        // The first hinge that splits the screen decides the posture (an occluding-only hinge changes nothing for us).
        val hinge = window.windowPosture.hingeList.firstOrNull { it.isSeparating || it.isOccluding }
        val posture = when {
            window.windowPosture.isTabletop -> Posture.TABLETOP
            hinge != null && hinge.isVertical && !hinge.isFlat -> Posture.BOOK
            else -> Posture.FLAT
        }
        AdaptiveInfo(config.screenWidthDp, config.screenHeightDp, posture, hinge?.bounds.takeIf { posture != Posture.FLAT })
    }
    CompositionLocalProvider(LocalAdaptiveInfo provides info, content = content)
}
