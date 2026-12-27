@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package app.fieldtick.settings.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import app.fieldtick.model.SettingsSearch
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * "Show me this row" handed from a search result on the Settings root to the page it opens. The root writes the request
 * just before it navigates; the page's [SettingsScaffold] scrolls to the row with that title, [searchTarget] highlights
 * it, and the request is consumed when the highlight has faded (or when the page has no such row).
 */
object SettingsSearchFocus {
    /** A request is stale after this long (the navigation did not happen), so a later visit is not scrolled by it. */
    const val MAX_AGE_MS = 10_000L

    /** How long the highlight stays at full strength, then fades out over [FADE_MS]; together about 1.5 s. */
    const val HOLD_MS = 900
    const val FADE_MS = 600

    class Request internal constructor(val title: String, internal val atMs: Long)

    private val _pending = MutableStateFlow<Request?>(null)
    val pending: StateFlow<Request?> = _pending.asStateFlow()

    fun request(title: String, nowMs: Long = System.currentTimeMillis()) {
        _pending.value = Request(title, nowMs)
    }

    internal fun consume(request: Request) {
        _pending.compareAndSet(request, null)
    }

    /** For tests. */
    fun clear() {
        _pending.value = null
    }

    internal fun isFresh(request: Request, nowMs: Long = System.currentTimeMillis()): Boolean = nowMs - request.atMs <= MAX_AGE_MS
}

/** The row being looked for on the current page; provided by [SettingsScaffold], read by [searchTarget]. */
@Stable
internal class SearchFocusScope(val request: SettingsSearchFocus.Request) {
    private val wanted = SettingsSearch.normalize(request.title)

    /** A row with the wanted title has appeared (the scroll scan stops). */
    var placed by mutableStateOf(false)
        internal set

    fun matches(rowTitle: String): Boolean = SettingsSearch.normalize(rowTitle) == wanted

    fun finish() = SettingsSearchFocus.consume(request)
}

internal val LocalSearchFocus = compositionLocalOf<SearchFocusScope?> { null }

/**
 * Marks a row as a possible search target: when it is the row the search asked for, it scrolls into view and flashes a
 * highlight that fades after about 1.5 s. A no-op for every other row, so all row components can apply it.
 */
@Composable
internal fun Modifier.searchTarget(title: String): Modifier {
    val scope = LocalSearchFocus.current
    val requester = remember { BringIntoViewRequester() }
    val strength = remember { Animatable(0f) }
    val hit = scope != null && scope.matches(title)
    LaunchedEffect(scope, hit) {
        if (!hit || scope == null) return@LaunchedEffect
        strength.snapTo(1f)
        scope.placed = true
        requester.bringIntoView()
        delay(SettingsSearchFocus.HOLD_MS.toLong())
        strength.animateTo(0f, tween(SettingsSearchFocus.FADE_MS))
        scope.finish()
    }
    if (!hit) return this
    val colour = MaterialTheme.colorScheme.primary
    return this
        .bringIntoViewRequester(requester)
        .drawWithContent {
            drawContent()
            val a = strength.value
            if (a > 0f) {
                val corner = CornerRadius(16.dp.toPx())
                drawRoundRect(colour.copy(alpha = 0.16f * a), cornerRadius = corner)
                drawRoundRect(colour.copy(alpha = a), cornerRadius = corner, style = Stroke(2.dp.toPx()))
            }
        }
}
