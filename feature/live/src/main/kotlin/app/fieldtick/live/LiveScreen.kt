package app.fieldtick.live

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.foundation.ScrollState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import kotlinx.coroutines.delay
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import app.fieldtick.designsystem.FtPrimaryButton
import app.fieldtick.model.LinkState

/**
 * The Live (home) screen. Stateless: render [state], report intents through [actions].
 *
 * Layouts:
 * - compact (phones, portrait): one scrolling column, hero on top, floating toolbar at the bottom;
 * - two-pane (landscape, unfolded foldables, tablets): hero and readouts left, chart right;
 *   on short landscape screens the toolbar becomes vertical on the end edge.
 *
 * While a survey runs, the Stop survey FAB sits on the toolbar's line, to the right of the
 * "Mark find" FAB (portrait, two-pane) or directly below it (vertical landscape toolbar).
 *
 * The screen applies `WindowInsets.safeDrawing` itself; a hosting Scaffold should consume its
 * own insets (`Modifier.consumeWindowInsets`) before placing it.
 */
/**
 * Slot for the group-mode members strip (shown under the status row while a group outing runs). The host app
 * provides it; the Live module knows nothing about groups.
 */
val LocalLiveGroupStrip = androidx.compose.runtime.staticCompositionLocalOf<(@Composable () -> Unit)?> { null }

/**
 * Slot for a recommendation card the host app offers while a long survey runs (e.g. the battery optimisation
 * hint); shown with the situational cards under the hero. Null shows nothing.
 */
val LocalLiveRecommendation = androidx.compose.runtime.staticCompositionLocalOf<(@Composable () -> Unit)?> { null }

/**
 * A foldable half-open on a horizontal hinge (tabletop posture): the window-pixel Y of the hinge's top and bottom
 * edges. The host app provides it from the window's fold; Live then keeps the readout above the hinge and the chart,
 * tiles and controls below it. Null (the default) is every other posture.
 */
data class LiveTabletop(val hingeTopPx: Float, val hingeBottomPx: Float)

val LocalLiveTabletop = androidx.compose.runtime.staticCompositionLocalOf<LiveTabletop?> { null }

/** Gap between the floating field toolbar and the snackbar above it. */
private val SnackbarGap = 8.dp

/** Distance between the bottom of the toolbar stack and the screen's safe edge (see [LiveScreen]). */
private val FloatingBottomInset = 16.dp

/** Bottom inset used before the toolbar has been measured (and without one it is just [SnackbarGap]). */
val LiveSnackbarBottomOffset = 96.dp

/**
 * Bottom inset of the Live snackbar host: it floats just above the field toolbar, whatever its measured height
 * ([toolbarHeight], 0 when no toolbar floats at the bottom: glove mode and large fonts make it taller than a constant).
 */
fun liveSnackbarInset(toolbarHeight: Dp): Dp = if (toolbarHeight <= 0.dp) SnackbarGap else toolbarHeight + FloatingBottomInset + SnackbarGap

/**
 * Height of the snackbar currently shown over the Live screen (0 when none). The scrolling content makes room for it, so
 * the last controls (Record) can always be scrolled clear of a long-lived snackbar instead of being hidden under it.
 */
val LocalLiveSnackbarHeight = compositionLocalOf { 0.dp }

/**
 * Height of a docked card over the bottom of the screen that stays until the user closes it (the quick-capture panel; 0
 * when none). Unlike a snackbar it is long-lived, so the one-column Live layout makes the hero smaller to stay above it
 * ([liveHeroRoom]) instead of letting it slide under the card.
 */
val LocalLiveDockedHeight = compositionLocalOf { 0.dp }

/** Height left for the hero above a docked card: the screen minus its bottom clearance, the top gap and the status row (which may wrap to a second line). */
internal fun liveHeroRoom(maxHeight: Dp, bottomClearance: Dp, fontScale: Float = 1f): Dp =
    maxHeight - bottomClearance - (88.dp + 34.dp * (fontScale.coerceAtLeast(1f) - 1f))

/**
 * Bottom clearance of the scrolling content: the floating controls, or the snackbar above them when it shows.
 * [snackbarInset] is where the snackbar sits ([liveSnackbarInset]).
 */
internal fun liveContentClearance(toolbarClearance: Dp, snackbarHeight: Dp, snackbarInset: Dp = LiveSnackbarBottomOffset): Dp =
    if (snackbarHeight <= 0.dp) toolbarClearance else maxOf(toolbarClearance, snackbarInset) + snackbarHeight + SnackbarGap

/**
 * Scroll state of a Live column. When the snackbar appears while the user is at the end of the content (where Record is),
 * the content follows to the new end so Record stays above the snackbar without any scrolling by the user.
 */
@Composable
private fun rememberLiveScrollState(): ScrollState {
    val scroll = rememberScrollState()
    val shown = LocalLiveSnackbarHeight.current > 0.dp
    LaunchedEffect(shown) {
        if (!shown) return@LaunchedEffect
        val atEnd = scroll.value >= scroll.maxValue - 4
        if (atEnd) {
            withFrameNanos { }
            withFrameNanos { }
            scroll.animateScrollTo(scroll.maxValue)
        }
    }
    return scroll
}

@Composable
fun LiveScreen(
    state: LiveUiState,
    actions: LiveActions,
    modifier: Modifier = Modifier,
    /** Reports the measured height of the floating toolbar stack at the bottom (0 when there is none), for the snackbar anchor. */
    onToolbarHeightChange: (Dp) -> Unit = {},
) {
    LiveTheme(state.display, state.reduceMotion) {
        KeepScreenOn(state.display.keepScreenOn)
        Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            val autoHide = remember { ToolbarAutoHide() }
            BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).nestedScroll(autoHide)) {
                val tabletop = LocalLiveTabletop.current
                val twoPane = tabletop == null && maxWidth >= 600.dp && maxWidth >= maxHeight * 0.9f
                val shortLandscape = twoPane && maxHeight < 520.dp
                // The real height of the floating controls (toolbar + Stop survey), so the scrolling content can
                // always be scrolled fully clear of them.
                var floatingPx by remember { mutableIntStateOf(0) }
                val density = LocalDensity.current
                // Measured toolbar height + its bottom inset + 16 dp, so the last item can always scroll fully above it.
                val clearance = with(density) { floatingPx.toDp() } + FloatingBottomInset + 16.dp
                // Never hide the toolbar while an alarm is active.
                val hideFraction by animateFloatAsState(
                    if (autoHide.hidden && state.alarms.active.isEmpty()) 1f else 0f,
                    if (state.reduceMotion) snap() else tween(220),
                    label = "toolbarHide",
                )
                LaunchedEffect(autoHide.tick) { autoHide.restAfterScroll() }
                // Without a connection and survey there is nothing a field toolbar can act on.
                val showToolbar = state.surveying || state.link.state != LinkState.DISCONNECTED
                val snackbarHeight = LocalLiveSnackbarHeight.current
                val bottomToolbarHeight = if (showToolbar && !shortLandscape) with(density) { floatingPx.toDp() } else 0.dp
                val reportToolbarHeight by rememberUpdatedState(onToolbarHeightChange)
                LaunchedEffect(bottomToolbarHeight) { reportToolbarHeight(bottomToolbarHeight) }
                val snackbarInset = liveSnackbarInset(bottomToolbarHeight)
                CompositionLocalProvider(LocalToolbarClearance provides liveContentClearance(if (showToolbar) clearance else 0.dp, snackbarHeight, snackbarInset)) {
                    if (tabletop != null) {
                        TabletopPane(state, actions, maxWidth, tabletop)
                    } else if (shortLandscape) {
                        LandscapePane(state, actions, maxWidth, maxHeight)
                    } else if (twoPane) {
                        TwoPane(state, actions, maxWidth, maxHeight)
                    } else {
                        SinglePane(state, actions, maxWidth, maxHeight)
                    }
                }
                if (!showToolbar) {
                    // Nothing floats; the clearance above is 0 already.
                } else if (shortLandscape) {
                    // Stop survey sits below the "Mark find" FAB inside the vertical toolbar group.
                    LiveToolbar(
                        state, actions, vertical = true,
                        modifier = Modifier.align(Alignment.CenterEnd).padding(end = 12.dp)
                            .graphicsLayer { translationX = hideFraction * (size.width + 48.dp.toPx()); alpha = 1f - hideFraction },
                        compact = true,
                    )
                } else {
                    // [toolbar][Mark find][Stop survey] on one line; its measured height drives the content clearance.
                    LiveToolbar(
                        state, actions, vertical = false,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = FloatingBottomInset)
                            .onSizeChanged { floatingPx = it.height }
                            .graphicsLayer { translationY = hideFraction * (size.height + (FloatingBottomInset + 24.dp).toPx()); alpha = 1f - hideFraction },
                        compact = maxWidth < 412.dp,
                    )
                }
            }
        }
        state.rock?.let { RockMeasurementSheet(it, state, actions) }
        // The pinpoint mode covers Live until the user leaves it.
        if (state.peak.pinpoint != null) PinpointScreen(state, actions)
    }
}

/**
 * Exit-on-scroll for the floating toolbar: hides while the content scrolls down, shows again on scroll up or once the
 * scrolling has been at rest for about a second. The toolbar keeps its measured size while hidden (it only slides and fades),
 * so the content clearance never changes.
 */
@Stable
internal class ToolbarAutoHide : NestedScrollConnection {
    var hidden by mutableStateOf(false)
        private set

    /** Bumped by every scroll event, so the rest timer restarts. */
    var tick by mutableIntStateOf(0)
        private set

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (consumed.y < -2f) {
            hidden = true
            tick++
        } else if (consumed.y > 2f) {
            hidden = false
        }
        return Offset.Zero
    }

    suspend fun restAfterScroll() {
        if (!hidden) return
        delay(1000)
        hidden = false
    }
}

/** Bottom padding the scrolling columns need to clear the floating controls (measured in [LiveScreen]). */
private val LocalToolbarClearance = compositionLocalOf { 104.dp }

/** Bottom clearance for the scrolling columns: the measured toolbar (and Stop survey button) stack. */
@Composable
private fun toolbarClearance(@Suppress("UNUSED_PARAMETER") state: LiveUiState): Dp = LocalToolbarClearance.current

@Composable
private fun SinglePane(state: LiveUiState, actions: LiveActions, maxWidth: Dp, maxHeight: Dp) {
    val tokens = LocalLiveTokens.current
    val docked = LocalLiveDockedHeight.current
    val heroSize = min(min(maxWidth - tokens.pad * 2, 340.dp), maxHeight * 0.44f).coerceAtLeast(200.dp).let { normal ->
        // A docked card (quick capture) never covers the dose: the hero takes what is left above it, down to a floor.
        if (docked > 0.dp) min(normal, liveHeroRoom(maxHeight, toolbarClearance(state), LocalDensity.current.fontScale)).coerceAtLeast(150.dp) else normal
    }
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberLiveScrollState())
            .padding(horizontal = tokens.pad)
            .padding(top = 8.dp, bottom = toolbarClearance(state)),
        verticalArrangement = Arrangement.spacedBy(tokens.gap),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        StatusRow(state, onOpenStatus = actions.onOpenStatus, onChip = actions.onOpenStatusChip, actions = actions)
        LocalLiveGroupStrip.current?.invoke()
        BannerOverHero(state, actions, heroSize)
        ConnectButton(state, actions)
        ContextCards(state, actions)
        if (hasData(state)) {
            MetricTiles(state)
            ChartCard(state, actions.onChartRangeChange, actions.onChartLogScaleChange, Modifier.fillMaxWidth(), chartHeight = 190.dp)
        }
        SessionCardIfUseful(state, actions)
    }
}

/**
 * Tabletop posture (foldable half-open, screen on a table or a stand): the status and the hero reading fill the half
 * above the hinge and are never scrolled; the tiles, chart, cards and the floating toolbar sit in the half below it,
 * where the hand is. Nothing is drawn across the hinge.
 */
@Composable
private fun TabletopPane(state: LiveUiState, actions: LiveActions, maxWidth: Dp, split: LiveTabletop) {
    val tokens = LocalLiveTokens.current
    val density = LocalDensity.current
    // The pane's own top in window pixels: the hinge position is a window coordinate.
    var originPx by remember { mutableFloatStateOf(0f) }
    val topHeight = with(density) { (split.hingeTopPx - originPx).coerceAtLeast(0f).toDp() }
    val hingeHeight = with(density) { (split.hingeBottomPx - split.hingeTopPx).coerceAtLeast(0f).toDp() }
    Column(Modifier.fillMaxSize().onGloballyPositioned { originPx = it.positionInWindow().y }) {
        Column(
            Modifier.fillMaxWidth().height(topHeight).clipToBounds().padding(horizontal = tokens.pad).padding(top = 8.dp),
            verticalArrangement = Arrangement.spacedBy(tokens.gap),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            StatusRow(state, onOpenStatus = actions.onOpenStatus, onChip = actions.onOpenStatusChip, actions = actions)
            LocalLiveGroupStrip.current?.invoke()
            BannerOverHero(state, actions, min(min(maxWidth - tokens.pad * 2, 340.dp), topHeight - 72.dp).coerceAtLeast(160.dp))
        }
        Spacer(Modifier.height(hingeHeight))
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberLiveScrollState())
                .padding(horizontal = tokens.pad)
                .padding(top = 8.dp, bottom = toolbarClearance(state)),
            verticalArrangement = Arrangement.spacedBy(tokens.gap),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            ConnectButton(state, actions)
            ContextCards(state, actions)
            if (hasData(state)) {
                MetricTiles(state)
                ChartCard(state, actions.onChartRangeChange, actions.onChartLogScaleChange, Modifier.fillMaxWidth(), chartHeight = 190.dp)
            }
            SessionCardIfUseful(state, actions)
        }
    }
}

/** Tall two-pane (unfolded foldable, tablet): readouts left, chart right, toolbar at the bottom. */
@Composable
private fun TwoPane(state: LiveUiState, actions: LiveActions, maxWidth: Dp, maxHeight: Dp) {
    val tokens = LocalLiveTokens.current
    Row(
        Modifier.fillMaxSize().padding(horizontal = tokens.pad),
        horizontalArrangement = Arrangement.spacedBy(tokens.gap + 8.dp),
    ) {
        val leftWidth = (maxWidth - tokens.pad * 2) * 0.44f
        Column(
            Modifier
                .weight(0.44f)
                .fillMaxHeight()
                .verticalScroll(rememberLiveScrollState())
                .padding(top = 8.dp, bottom = toolbarClearance(state)),
            verticalArrangement = Arrangement.spacedBy(tokens.gap),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            StatusRow(state, onOpenStatus = actions.onOpenStatus, onChip = actions.onOpenStatusChip, actions = actions)
            LocalLiveGroupStrip.current?.invoke()
            BannerOverHero(state, actions, min(min(leftWidth, 400.dp), maxHeight * 0.5f).coerceAtLeast(200.dp))
            ConnectButton(state, actions)
            if (hasData(state)) MetricTiles(state)
            ContextCards(state, actions)
        }
        Column(
            Modifier.weight(0.56f).fillMaxHeight().padding(top = 8.dp, bottom = toolbarClearance(state)),
            verticalArrangement = Arrangement.spacedBy(tokens.gap),
        ) {
            ChartCard(
                state, actions.onChartRangeChange, actions.onChartLogScaleChange,
                Modifier.fillMaxWidth().weight(1f),
                fillHeight = true,
            )
            SessionCardIfUseful(state, actions)
        }
    }
}

/**
 * Short landscape (phone on a chest or handlebar mount): the hero owns the left half at full
 * height; status, alarms and the chart scroll on the right; the toolbar sits on the end edge.
 */
@Composable
private fun LandscapePane(state: LiveUiState, actions: LiveActions, maxWidth: Dp, maxHeight: Dp) {
    val tokens = LocalLiveTokens.current
    Row(
        Modifier.fillMaxSize().padding(start = tokens.pad, end = LandscapeToolbarClearance),
        horizontalArrangement = Arrangement.spacedBy(tokens.gap + 4.dp),
    ) {
        val leftWidth = (maxWidth - tokens.pad - LandscapeToolbarClearance) * 0.42f
        val connectHeight = if (state.link.state == LinkState.DISCONNECTED) 72.dp else 0.dp
        Column(
            Modifier.weight(0.42f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            HeroReading(state, actions.onToggleHero, min(leftWidth, maxHeight - connectHeight - 16.dp).coerceAtLeast(160.dp))
            ConnectButton(state, actions)
        }
        Column(
            Modifier.weight(0.58f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(tokens.gap),
        ) {
            StatusRow(state, onOpenStatus = actions.onOpenStatus, onChip = actions.onOpenStatusChip, actions = actions)
            Banner(state, actions)
            ContextCards(state, actions)
            if (hasData(state)) {
                // The chart first: with the tiles above it, only its header fit on a ~400 dp tall screen (the
                // hero already shows the value; the tiles follow below).
                ChartCard(
                    state, actions.onChartRangeChange, actions.onChartLogScaleChange,
                    Modifier.fillMaxWidth(),
                    chartHeight = (maxHeight - LandscapeChartChrome).coerceAtLeast(150.dp),
                )
                MetricTiles(state)
            }
            SessionCardIfUseful(state, actions)
        }
    }
}

private val LandscapeToolbarClearance = 100.dp

/** Status row, chart title, range row and paddings above/below the landscape chart's plot. */
private val LandscapeChartChrome = 220.dp

/** Tiles and chart only make sense once there is something to show. */
private fun hasData(state: LiveUiState) = state.reading != null || state.chart.history.isNotEmpty()

/**
 * The alarm banner and the hero share one slot of [heroSize]: when the banner appears the hero shrinks by its
 * height instead of everything below moving down, so the tiles, chart and session buttons stay where the user's
 * finger expects them (an alarm is exactly when they get tapped). Only if the hero would drop below
 * [MinHeroWithBanner] (the hero's design minimum: its chip and label still fit) does the content below move a little —
 * on a ≥ 412 dp wide phone it doesn't.
 */
@Composable
private fun BannerOverHero(state: LiveUiState, actions: LiveActions, heroSize: Dp) {
    val gap = LocalLiveTokens.current.gap
    SubcomposeLayout(Modifier.fillMaxWidth()) { constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val banner = subcompose("banner") { Column(Modifier.fillMaxWidth()) { Banner(state, actions) } }.map { it.measure(loose) }
        val bannerH = banner.maxOfOrNull { it.height } ?: 0
        val gapPx = if (bannerH > 0) gap.roundToPx() else 0
        val slot = heroSize.roundToPx()
        val heroPx = (slot - bannerH - gapPx).coerceIn(min(MinHeroWithBanner, heroSize).roundToPx(), slot)
        val hero = subcompose("hero") { HeroReading(state, actions.onToggleHero, heroPx.toDp()) }.map { it.measure(loose) }
        val heroH = hero.maxOfOrNull { it.height } ?: 0
        val width = constraints.maxWidth
        layout(width, maxOf(slot, bannerH + gapPx + heroH)) {
            banner.forEach { it.place(0, 0) }
            hero.forEach { it.place((width - it.width) / 2, bannerH + gapPx) }
        }
    }
}

private val MinHeroWithBanner = 200.dp

@Composable
private fun ColumnScope.Banner(state: LiveUiState, actions: LiveActions) {
    val motion = MaterialTheme.motionScheme
    AnimatedVisibility(
        visible = state.alarms.active.isNotEmpty(),
        enter = expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec()),
        exit = shrinkVertically(motion.defaultSpatialSpec()) + fadeOut(motion.defaultEffectsSpec()),
    ) {
        AlarmBanner(state.alarms, actions.onAcknowledgeAlarms)
    }
    if (state.alarmNotificationsBlocked) NotificationsBlockedCard(actions.onFixAlarmNotifications)
    // The active sound profile plays no alarm sounds (an explicit edit): never silent about it while surveying.
    // Muting silences everything, alarms included: the same warning, and one tap unmutes.
    state.audio.activeProfile().takeIf { state.surveying && (state.audio.muted || it.alarms == app.fieldtick.model.AlarmSounds.OFF) }?.let {
        if (state.audio.muted) SoundAlarmsOffCard(it, onChange = actions.onToggleMute, muted = true)
        else SoundAlarmsOffCard(it, onChange = { actions.onOpenStatusChip(StatusChipKind.SOUND) })
    }
}

/** Situational cards: find-my-detector, background capture or the "no background" hint. */
@Composable
private fun ContextCards(state: LiveUiState, actions: LiveActions) {
    state.findDetector?.takeIf { state.link.state != LinkState.CONNECTED }?.let {
        FindDetectorCard(it, state.nowWallMs, actions.onLocatorBeep, actions.onNavigateToDetector)
    }
    if (state.background.phase == BackgroundPhase.CAPTURING) BackgroundCaptureCard(state.background, actions.onCancelBackground)
    PeakCard(state.peak, actions)
    // Hints and advice: one card shows as it is, several fold into one "N notices" row (they used to push the tiles away).
    NoticeStack {
        CpsCompareBanner(state.display.hero)
        LocalLiveRecommendation.current?.invoke()
        when (state.background.phase) {
            BackgroundPhase.NOT_SET -> if (state.link.state == LinkState.CONNECTED && state.reading != null) {
                NoBackgroundCard(actions.onSetBackground)
            }
            BackgroundPhase.SET -> if (state.background.unsteady) {
                BackgroundUnsteadyCard(actions.onSetBackground, actions.onDismissBackgroundWarning)
            }
            BackgroundPhase.CAPTURING -> Unit
        }
    }
}

@Composable
private fun SessionCardIfUseful(state: LiveUiState, actions: LiveActions) {
    // Keep the session card available during a survey so the recording controls stay reachable
    // even while the detector is reconnecting. Without a survey or recording there is nothing
    // to show. (Stop survey itself floats with the toolbar — see LiveScreen.)
    if (!state.surveying && state.link.state == LinkState.DISCONNECTED && !state.recording.active) return
    SessionCard(state, actions)
}

@Composable
private fun ConnectButton(state: LiveUiState, actions: LiveActions) {
    if (state.link.state != LinkState.DISCONNECTED) return
    val tokens = LocalLiveTokens.current
    FtPrimaryButton(
        onClick = actions.onConnect,
        modifier = Modifier.heightIn(min = if (tokens.glove) 72.dp else 56.dp).widthIn(min = 220.dp),
        contentPadding = ButtonDefaults.contentPaddingFor(56.dp),
    ) {
        Text(stringResource(R.string.live_connect), style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun KeepScreenOn(enabled: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, enabled) {
        val before = view.keepScreenOn
        view.keepScreenOn = enabled
        onDispose { view.keepScreenOn = before }
    }
}

