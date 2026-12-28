package app.fieldtick.ui.nav

import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.Transition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import kotlinx.coroutines.flow.first

/**
 * Suspends until the current page has finished the transition that brought it on screen. A page that closes itself
 * right after it opens (a find deleted elsewhere, a group already left) waits for this before it navigates.
 *
 * navigation3 1.2.2's `NavDisplay` cannot take a navigation in the frame its transition ends. Its scene clean-up
 * (NavDisplay.kt:853-869) runs whenever the scene transition is not running and keeps only the transition's current
 * *target*. Not running is also the state between a new target being set and that animation's first frame, so when the
 * clean-up first sees the end of the opening transition after the next navigation has already retargeted it, it drops the
 * page still on screen, and the next frame crashes with `NoSuchElementException: Key AnimatedSceneKey(...) is missing in
 * the map` (NavDisplay.kt:847). (1.3.0 alpha gates the clean-up on current == target instead.)
 *
 * The page's enter transition is a child of the scene transition and settles only when the scene transition ends, also
 * when the page is uncovered by back (its fade is shorter than the outgoing slide); see PageShownTest.
 *
 * The shell provides it for every page ([withPageShown]); elsewhere (screen tests, previews) it returns at once.
 */
val LocalAwaitPageShown = staticCompositionLocalOf<suspend () -> Unit> { {} }

/** Waits until this page's enter transition has settled, then one more frame (see [LocalAwaitPageShown]). */
internal suspend fun Transition<EnterExitState>.awaitShown() {
    snapshotFlow { !isRunning && currentState == EnterExitState.Visible && targetState == EnterExitState.Visible }.first { it }
    withFrameNanos { }
}

/** Provides [LocalAwaitPageShown] to every entry of [provider], from the `NavDisplay` transition the entry is shown in. */
internal fun <K : Any> withPageShown(provider: (K) -> NavEntry<K>): (K) -> NavEntry<K> = { key ->
    val entry = provider(key)
    NavEntry(key, entry.contentKey, entry.metadata) {
        val transition = LocalNavAnimatedContentScope.current.transition
        val await: suspend () -> Unit = remember(transition) { { transition.awaitShown() } }
        CompositionLocalProvider(LocalAwaitPageShown provides await) { entry.Content() }
    }
}
