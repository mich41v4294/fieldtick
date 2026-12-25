package app.fieldtick.live

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.BluetoothSearching
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import app.fieldtick.model.LinkState

/**
 * The Live (home) screen. Stateless: render [state], report intents through [actions].
 *
 * Layouts:
 * - compact (phones, portrait): one scrolling column, hero on top, floating toolbar at the bottom;
 * - two-pane (landscape, unfolded foldables, tablets): hero and readouts left, chart right;
 *   on short landscape screens the toolbar becomes vertical on the end edge.
 *
 * The screen applies `WindowInsets.safeDrawing` itself; a hosting Scaffold should consume its
 * own insets (`Modifier.consumeWindowInsets`) before placing it.
 */
@Composable
fun LiveScreen(state: LiveUiState, actions: LiveActions, modifier: Modifier = Modifier) {
    LiveTheme(state.display, state.reduceMotion) {
        KeepScreenOn(state.display.keepScreenOn)
        Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                val twoPane = maxWidth >= 600.dp && maxWidth >= maxHeight * 0.9f
                val shortLandscape = twoPane && maxHeight < 520.dp
                if (shortLandscape) {
                    LandscapePane(state, actions, maxWidth, maxHeight)
                } else if (twoPane) {
                    TwoPane(state, actions, maxWidth, maxHeight)
                } else {
                    SinglePane(state, actions, maxWidth, maxHeight)
                }
                if (shortLandscape) {
                    LiveToolbar(state, actions, vertical = true, modifier = Modifier.align(Alignment.CenterEnd).padding(end = 12.dp))
                } else {
                    LiveToolbar(state, actions, vertical = false, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp))
                }
            }
        }
        state.rock?.let { RockMeasurementSheet(it, state, actions) }
    }
}

private val ToolbarClearance = 104.dp

@Composable
private fun SinglePane(state: LiveUiState, actions: LiveActions, maxWidth: Dp, maxHeight: Dp) {
    val tokens = LocalLiveTokens.current
    val heroSize = min(min(maxWidth - tokens.pad * 2, 340.dp), maxHeight * 0.44f).coerceAtLeast(200.dp)
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = tokens.pad)
            .padding(top = 8.dp, bottom = ToolbarClearance),
        verticalArrangement = Arrangement.spacedBy(tokens.gap),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        StatusRow(state, onOpenStatus = actions.onOpenStatus)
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
                .verticalScroll(rememberScrollState())
                .padding(top = 8.dp, bottom = ToolbarClearance),
            verticalArrangement = Arrangement.spacedBy(tokens.gap),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            StatusRow(state, onOpenStatus = actions.onOpenStatus)
            BannerOverHero(state, actions, min(min(leftWidth, 400.dp), maxHeight * 0.5f).coerceAtLeast(200.dp))
            ConnectButton(state, actions)
            if (hasData(state)) MetricTiles(state)
            ContextCards(state, actions)
        }
        Column(
            Modifier.weight(0.56f).fillMaxHeight().padding(top = 8.dp, bottom = ToolbarClearance),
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
            StatusRow(state, onOpenStatus = actions.onOpenStatus)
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
}

/** Situational cards: find-my-detector, background capture or the "no background" hint. */
@Composable
private fun ContextCards(state: LiveUiState, actions: LiveActions) {
    state.findDetector?.takeIf { state.link.state != LinkState.CONNECTED }?.let {
        FindDetectorCard(it, state.nowWallMs, actions.onLocatorBeep, actions.onNavigateToDetector)
    }
    when (state.background.phase) {
        BackgroundPhase.CAPTURING -> BackgroundCaptureCard(state.background, actions.onCancelBackground)
        BackgroundPhase.NOT_SET -> if (state.link.state == LinkState.CONNECTED && state.reading != null) {
            NoBackgroundCard(actions.onSetBackground)
        }
        BackgroundPhase.SET -> if (state.background.unsteady) {
            BackgroundUnsteadyCard(actions.onSetBackground, actions.onDismissBackgroundWarning)
        }
    }
}

@Composable
private fun SessionCardIfUseful(state: LiveUiState, actions: LiveActions) {
    // Keep the session card available during a survey so Stop survey remains reachable even while
    // the detector is reconnecting. Without a survey or recording there is nothing to show.
    if (!state.surveying && state.link.state == LinkState.DISCONNECTED && !state.recording.active) return
    SessionCard(state, actions)
}

@Composable
private fun ConnectButton(state: LiveUiState, actions: LiveActions) {
    if (state.link.state != LinkState.DISCONNECTED) return
    val tokens = LocalLiveTokens.current
    Button(
        onClick = actions.onConnect,
        modifier = Modifier.heightIn(min = if (tokens.glove) 72.dp else 56.dp).widthIn(min = 220.dp),
        contentPadding = ButtonDefaults.contentPaddingFor(56.dp),
    ) {
        Icon(Icons.AutoMirrored.Rounded.BluetoothSearching, null, Modifier.size(24.dp))
        Spacer(Modifier.size(10.dp))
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

