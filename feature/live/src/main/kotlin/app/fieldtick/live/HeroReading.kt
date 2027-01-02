package app.fieldtick.live

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.BluetoothSearching
import androidx.compose.material.icons.automirrored.rounded.TrendingDown
import androidx.compose.material.icons.automirrored.rounded.TrendingFlat
import androidx.compose.material.icons.automirrored.rounded.TrendingUp
import androidx.compose.material.icons.rounded.SensorsOff
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.runtime.getValue
import app.fieldtick.designsystem.FtLoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toPath
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.fieldtick.designsystem.FtProgressBar
import app.fieldtick.designsystem.levelColor
import app.fieldtick.live.LiveVisuals.HeroMode
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.model.HeroValue
import app.fieldtick.model.Trend
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * The signature element: the live value inside a shape that morphs from a soft cookie (calm)
 * through a soft burst (interesting) to a spiky burst (hot) as the level rises. Calm states are
 * a quiet tint; elevated states become a saturated fill. Each new reading nudges the shape
 * (a small turn and a breath) so a frozen value is visibly frozen.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun HeroReading(
    state: LiveUiState,
    onToggle: () -> Unit,
    size: Dp,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalLiveTokens.current
    val motion = MaterialTheme.motionScheme
    val reading = state.reading
    val mode = LiveVisuals.heroMode(state)
    val level = if (mode == HeroMode.NO_DATA) AlarmLevel.CONNECTION_LOST else state.level
    val palette = levelPalette(level)
    val loud = mode == HeroMode.NO_DATA || (mode == HeroMode.VALUE && (level != AlarmLevel.NONE || tokens.sunlight))
    val neutral = mode == HeroMode.CONNECTING || mode == HeroMode.RECONNECTING || mode == HeroMode.DISCONNECTED || mode == HeroMode.WAITING

    val fillTarget = when {
        neutral -> MaterialTheme.colorScheme.surfaceContainerHighest
        loud -> palette.strong
        else -> palette.soft
    }
    val contentTarget = when {
        neutral -> MaterialTheme.colorScheme.onSurface
        loud -> palette.onStrong
        else -> palette.onSoft
    }
    val fill by animateColorAsState(fillTarget, motion.slowEffectsSpec(), label = "heroFill")
    val content by animateColorAsState(contentTarget, motion.slowEffectsSpec(), label = "heroContent")

    val morphTarget = LiveVisuals.morphProgress(level, reading?.intensity)
    val morph by animateFloatAsState(morphTarget, motion.slowSpatialSpec(), label = "heroMorph")

    // Each new sample: a small turn and a breath. Skipped entirely with reduced motion.
    val turn = remember { Animatable(0f) }
    val breath = remember { Animatable(1f) }
    val sampleKey = reading?.wallMs
    LaunchedEffect(sampleKey, tokens.reduceMotion) {
        if (tokens.reduceMotion) {
            breath.snapTo(1f)
            return@LaunchedEffect
        }
        if (sampleKey == null || mode != HeroMode.VALUE) return@LaunchedEffect
        val step = when (level) { AlarmLevel.NONE -> 4f; AlarmLevel.NOTICE -> 8f; else -> 14f }
        breath.snapTo(1.035f)
        turn.snapTo(turn.value % 360f)
        coroutineScope {
            launch { turn.animateTo(turn.value + step, motion.slowSpatialSpec()) }
            launch { breath.animateTo(1f, motion.slowSpatialSpec()) }
        }
    }

    // Hotspot: one bright flash of the halo when the detector first reports it.
    val flash = remember { Animatable(0f) }
    val hotspot = reading?.hotspot == true && mode == HeroMode.VALUE
    LaunchedEffect(hotspot) {
        if (hotspot && !tokens.reduceMotion) {
            flash.snapTo(1f)
            flash.animateTo(0f, tween(1200))
        }
    }
    // Slow halo pulse while WARNING/DANGER is active (never with reduced motion).
    val pulsing = !tokens.reduceMotion && mode == HeroMode.VALUE && level.ordinal >= AlarmLevel.WARNING.ordinal
    val staticHalo = if (hotspot || level.ordinal >= AlarmLevel.WARNING.ordinal) 0.35f else 0f
    // Read only in the draw phase, so the pulse never recomposes the hero.
    val pulse: () -> Float = if (pulsing) {
        val anim = rememberInfiniteTransition(label = "halo").animateFloat(
            0.15f, 0.55f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "haloAlpha",
        )
        val read: () -> Float = { anim.value }
        read
    } else {
        val read: () -> Float = { staticHalo }
        read
    }
    val haloColor = palette.strong

    val path = remember { Path() }
    val hatch = bestContent(levelColor(AlarmLevel.CONNECTION_LOST)).copy(alpha = 0.10f)
    val outline = if (tokens.sunlight) MaterialTheme.colorScheme.onSurface else Color.Transparent

    // The hero is a polite live region, but it must not chatter at 2 Hz: the spoken description
    // is pinned to an anchor that only moves on a mode/level/unit change or a > 20 % change.
    val anchorState = remember { mutableStateOf<SpokenAnchor?>(null) }
    val heroValue = reading?.let { if (state.display.hero == HeroValue.CPS) it.cps else it.doseRateMicroSvH } ?: Double.NaN
    val candidate = SpokenAnchor(mode, level, state.display.hero, heroValue, reading?.ratio)
    val previous = anchorState.value
    val spoken = if (previous == null || previous.mode != mode || previous.level != level || previous.hero != state.display.hero ||
        (mode == HeroMode.VALUE && LiveVisuals.shouldReannounce(previous.value, heroValue))
    ) candidate else previous
    SideEffect { anchorState.value = spoken }
    val shown = if (spoken.hero == HeroValue.CPS) spoken.value else state.display.doseRateUnit.fromMicroSvH(spoken.value)
    val spokenUnit = spokenUnit(spoken.hero, state.display.doseRateUnit, LiveFormat.twoSigHasFraction(shown))
    val description = heroDescription(state, spoken, spokenUnit)
    val toggleLabel = stringResource(
        if (state.display.hero == HeroValue.DOSE_RATE) R.string.live_hero_toggle_to_cps else R.string.live_hero_toggle_to_dose,
    )

    Box(
        modifier
            .size(size)
            .graphicsLayer { scaleX = breath.value; scaleY = breath.value }
            .drawWithCache {
                val m = Matrix()
                onDrawBehind {
                    // Leave room for the halo ring inside the bounds; the spiky shapes reach further out
                    // (their valleys are deep), with a tighter halo, so the content keeps its room.
                    val valueMorph = if (mode == HeroMode.VALUE) morph else 0f
                    val polygonSize = this.size.minDimension * HeroGeometry.polygonFraction(valueMorph)
                    val inset = (this.size.width - polygonSize) / 2f
                    path.rewind()
                    when {
                        mode == HeroMode.NO_DATA -> HeroShapes.lostStatic.toPath(0f, path)
                        neutral -> HeroShapes.neutralStatic.toPath(0f, path)
                        morph <= 1f -> HeroShapes.calmToNotice.toPath(morph.coerceIn(0f, 1f), path)
                        else -> HeroShapes.noticeToHot.toPath((morph - 1f).coerceIn(0f, 1f), path)
                    }
                    m.reset(); m.translate(inset, (this.size.height - polygonSize) / 2f); m.scale(polygonSize, polygonSize)
                    path.transform(m)
                    val rot = if (mode == HeroMode.VALUE) turn.value else 0f
                    rotate(rot) {
                        val haloAlpha = maxOf(pulse(), flash.value)
                        if (haloAlpha > 0f) {
                            scale(HeroGeometry.haloScale(valueMorph)) { drawPath(path, haloColor.copy(alpha = haloAlpha), style = Stroke(width = 5.dp.toPx())) }
                        }
                        drawPath(path, fill)
                        if (mode == HeroMode.NO_DATA) {
                            clipPath(path) {
                                val step = 18.dp.toPx()
                                var x = -this.size.height
                                while (x < this.size.width) {
                                    drawLine(hatch, Offset(x, this.size.height), Offset(x + this.size.height, 0f), strokeWidth = 7.dp.toPx())
                                    x += step
                                }
                            }
                        }
                        if (outline != Color.Transparent) drawPath(path, outline, style = Stroke(width = 3.dp.toPx()))
                        if (flash.value > 0f) {
                            drawPath(path, Color.White.copy(alpha = flash.value * 0.35f))
                        }
                    }
                }
            }
            .clearAndSetSemantics {
                contentDescription = description
                liveRegion = LiveRegionMode.Polite
                heading()
                if (mode == HeroMode.VALUE) {
                    role = Role.Button
                    onClick(label = toggleLabel) { onToggle(); true }
                }
            }
            .then(if (mode == HeroMode.VALUE) Modifier.clickable(onClickLabel = toggleLabel, onClick = onToggle) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        if (mode == HeroMode.VALUE) {
            HeroValueContent(state, reading!!, content, fill, size, morph = { morph })
        }
        val inner = size * 0.62f
        if (mode != HeroMode.VALUE) Column(
            Modifier.width(inner),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            when (mode) {
                HeroMode.VALUE -> Unit
                HeroMode.NO_DATA -> NoDataContent(state, content, size)
                HeroMode.CONNECTING, HeroMode.WAITING -> {
                    if (tokens.reduceMotion) {
                        Icon(Icons.AutoMirrored.Rounded.BluetoothSearching, null, Modifier.size(48.dp), tint = content)
                    } else {
                        FtLoadingIndicator(size = 56.dp, color = MaterialTheme.colorScheme.primary)
                    }
                    HeroCaption(stringResource(if (mode == HeroMode.WAITING) R.string.live_waiting else R.string.live_connecting), content)
                    state.link.deviceName?.let { HeroSub(it, content) }
                }
                HeroMode.RECONNECTING -> {
                    Icon(Icons.AutoMirrored.Rounded.BluetoothSearching, null, Modifier.size(44.dp), tint = content)
                    HeroCaption(stringResource(R.string.live_reconnecting), content)
                    val attempt = state.link.reconnectAttempt.coerceAtLeast(1)
                    HeroSub(
                        state.link.nextRetryInS?.let { stringResource(R.string.live_attempt_next, attempt, it) }
                            ?: stringResource(R.string.live_attempt, attempt),
                        content,
                    )
                    if (!tokens.reduceMotion) {
                        // FtProgressBar fills its parent; the box preserves the original 80% width.
                        Box(Modifier.fillMaxWidth(0.8f)) {
                            FtProgressBar(
                                modifier = Modifier.padding(top = 12.dp),
                                color = levelColor(AlarmLevel.CONNECTION_LOST),
                            )
                        }
                    }
                }
                HeroMode.DISCONNECTED -> {
                    Icon(Icons.Rounded.SensorsOff, null, Modifier.size(44.dp), tint = content)
                    HeroCaption(stringResource(R.string.live_not_connected), content)
                }
            }
        }
        if (state.link.simulator) {
            SimulatorBadge(Modifier.align(Alignment.TopCenter).padding(top = size * 0.04f))
        }
    }
}

fun levelText(level: AlarmLevel): Int = when (level) {
    AlarmLevel.NONE -> R.string.live_level_none
    AlarmLevel.NOTICE -> R.string.live_level_notice
    AlarmLevel.WARNING -> R.string.live_level_warning
    AlarmLevel.DANGER -> R.string.live_level_danger
    AlarmLevel.CONNECTION_LOST -> R.string.live_level_lost
}

/**
 * The live value, laid out inside the shape's inner circle: label, number and a "unit · trend ± error"
 * line, fitted (one uniform scale, centred) to the inner circle of the outline actually drawn at
 * [morph], so every level, locale and font scale stays inside. The anomaly badge straddles the
 * shape's bottom edge instead of competing with the number for room.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun HeroValueContent(state: LiveUiState, r: ReadingUiState, content: Color, fill: Color, size: Dp, morph: () -> Float) {
    val cpsHero = state.display.hero == HeroValue.CPS
    val unit = state.display.doseRateUnit
    // "≈": the detector has no dose rate of its own, FieldTick estimates it from the count rate.
    val value = if (cpsHero) LiveFormat.cps(r.cps) else (if (r.doseRateEstimated) "≈" else "") + LiveFormat.doseRate(r.doseRateMicroSvH, unit)
    val err = if (cpsHero) r.cpsErrPct else r.doseRateErrPct
    val labelStyle = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.6.sp)
    val badgeText = if (r.hotspot) {
        stringResource(R.string.live_hotspot) + (r.sigma?.takeIf { it > 0.0 }?.let { "\u00A0" + LiveFormat.sigma(it) } ?: "")
    } else null
    val density = LocalDensity.current
    val gap = with(density) { 4.dp.toPx() }
    val unitGap = with(density) { 2.dp.toPx() }
    // Keep the minimum label size in dp (not scaled up by fontScale) so long labels like
    // "DÁVKOVÝ PRÍKON" auto-shrink smoothly inside the shape's top chord instead of clipping.
    val labelMinSize = (7.5f / density.fontScale).sp

    Layout(
        modifier = Modifier.size(size),
        content = {
            Text(
                stringResource(if (cpsHero) R.string.live_count_rate else R.string.live_dose_rate).uppercase(),
                style = labelStyle,
                color = content,
                maxLines = 1,
                softWrap = false,
                autoSize = TextAutoSize.StepBased(minFontSize = labelMinSize, maxFontSize = labelStyle.fontSize, stepSize = 0.5.sp),
                modifier = Modifier.layoutId(HeroSlot.LABEL),
            )
            val valueSize = heroFontSize(value, size)
            Text(
                value,
                style = MaterialTheme.typography.displayLargeEmphasized.copy(
                    fontFeatureSettings = "tnum",
                    fontSize = valueSize,
                    lineHeight = 1.em,
                    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.Both),
                ),
                fontWeight = FontWeight.Black,
                color = content,
                maxLines = 1,
                softWrap = false,
                textAlign = TextAlign.Center,
                modifier = Modifier.layoutId(HeroSlot.VALUE),
            )
            Row(
                Modifier.layoutId(HeroSlot.UNIT),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (cpsHero) stringResource(R.string.live_cps) else LiveFormat.doseRateUnit(r.doseRateMicroSvH, unit),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = content,
                    maxLines = 1,
                    softWrap = false,
                )
                // A small hero (something docked over the screen's bottom) keeps value, unit and label and drops the
                // trend and ± error, which would otherwise be cut off.
                if (size >= 200.dp) {
                    TrendIcon(r.trend, content, Modifier.padding(start = 8.dp).size(18.dp))
                    Text(
                        LiveFormat.relErr(err),
                        style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                        color = content,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(start = 2.dp),
                    )
                }
            }
            if (badgeText != null) HotspotBadge(badgeText, content, fill, size, Modifier.layoutId(HeroSlot.BADGE))
        },
    ) { measurables, constraints ->
        val box = constraints.maxWidth.toFloat()
        val m = morph()
        val radius = HeroGeometry.safeRadius(m) * box
        val loose = Constraints(maxWidth = constraints.maxWidth)
        val value = measurables.first { it.layoutId == HeroSlot.VALUE }.measure(loose)
        val unitRow = measurables.first { it.layoutId == HeroSlot.UNIT }.measure(loose)
        val badge = measurables.firstOrNull { it.layoutId == HeroSlot.BADGE }?.measure(loose)
        val labelMeasurable = measurables.first { it.layoutId == HeroSlot.LABEL }
        // The label sits at the top of the stack, where the circle's chord is short: it gets that
        // chord (quantised, so a wobbling morph doesn't re-measure it every frame) and shrinks to fit.
        val labelH = labelMeasurable.minIntrinsicHeight(constraints.maxWidth)
        val stackH = labelH + value.height + unitGap + unitRow.height
        val chord = 2f * HeroGeometry.chordHalf(radius, stackH / 2f)
        val step = 4.dp.toPx()
        val labelW = ((chord / step).toInt() * step).toInt().coerceIn(1, constraints.maxWidth)
        val label = labelMeasurable.measure(Constraints(maxWidth = labelW))

        val heights = listOf(label.height.toFloat(), value.height.toFloat(), unitGap + unitRow.height)
        val total = heights.sum()
        var top = -total / 2f
        val lines = ArrayList<HeroGeometry.Line>(3)
        listOf(label.width, value.width, unitRow.width).forEachIndexed { i, w ->
            lines += HeroGeometry.Line(w / 2f, top, top + heights[i])
            top += heights[i]
        }
        // The badge straddles the valleys of the outline at the bottom (inside the box).
        val badgeCenter = badge?.let {
            (HeroGeometry.edgeRadius(m) * box).coerceAtMost(box / 2f - it.height / 2f - 1f)
        }
        val maxBottom = if (badge != null && badgeCenter != null) badgeCenter - badge.height / 2f - gap else null
        val fit = HeroGeometry.fit(lines, radius, maxBottom)
        val s = fit.scale

        layout(constraints.maxWidth, constraints.maxWidth) {
            val cx = box / 2f
            val cy = box / 2f + fit.offsetY
            var y = -total / 2f
            val placeables = listOf(label, value, unitRow)
            placeables.forEachIndexed { i, p ->
                val extraTop = if (i == 2) unitGap else 0f
                val lineCenter = y + extraTop + p.height / 2f
                p.placeWithLayer(
                    x = (cx - p.width / 2f).toInt(),
                    y = (cy + lineCenter * s - p.height / 2f).toInt(),
                ) {
                    scaleX = s
                    scaleY = s
                }
                y += heights[i]
            }
            if (badge != null && badgeCenter != null) {
                badge.place(((box - badge.width) / 2f).toInt(), (box / 2f + badgeCenter - badge.height / 2f).toInt())
            }
        }
    }
}

private enum class HeroSlot { LABEL, VALUE, UNIT, BADGE }

/**
 * "ANOMALY +12σ" as a badge on the shape's edge: one line (the label and σ are joined by a no-break
 * space, the text shrinks a little if needed); two lines only when even the smallest size can't fit
 * the hero's width (very narrow screens, huge font scale). Ringed in the shape's fill so it reads as
 * part of the shape where it overhangs the background.
 */
@Composable
private fun HotspotBadge(text: String, content: Color, fill: Color, heroSize: Dp, modifier: Modifier = Modifier) {
    val style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
    val minSize = 11.sp
    val padH = 10.dp
    val maxWidth = heroSize * 0.98f
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val singleLine = remember(text, style, maxWidth, density) {
        val avail = with(density) { (maxWidth - padH * 2 - 4.dp).roundToPx() }
        measurer.measure(text, style.copy(fontSize = minSize), maxLines = 1, softWrap = false).size.width <= avail
    }
    Surface(
        shape = CircleShape,
        color = content,
        contentColor = fill,
        border = BorderStroke(2.dp, fill),
        modifier = modifier.widthIn(max = maxWidth),
    ) {
        if (singleLine) {
            Text(
                text,
                style = style,
                maxLines = 1,
                softWrap = false,
                autoSize = TextAutoSize.StepBased(minFontSize = minSize, maxFontSize = style.fontSize, stepSize = 0.5.sp),
                modifier = Modifier.padding(horizontal = padH, vertical = 5.dp),
            )
        } else {
            Text(
                text.replace('\u00A0', ' '),
                style = style.copy(fontSize = minSize, lineHeight = 14.sp),
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = padH, vertical = 5.dp),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun NoDataContent(state: LiveUiState, content: Color, size: Dp) {
    Icon(Icons.Rounded.SensorsOff, null, Modifier.size(40.dp), tint = content)
    Text(
        stringResource(R.string.live_no_data),
        style = MaterialTheme.typography.displaySmallEmphasized,
        fontSize = (size.value * 0.15f).sp,
        fontWeight = FontWeight.Black,
        color = content,
        maxLines = 1,
        softWrap = false,
    )
    Text(
        stringResource(R.string.live_connection_lost),
        style = MaterialTheme.typography.titleMedium,
        color = content,
        maxLines = 1,
    )
    val r = state.reading
    val last = state.link.lastDataWallMs ?: r?.wallMs
    if (r != null && last != null) {
        val cpsHero = state.display.hero == HeroValue.CPS
        Text(
            stringResource(
                R.string.live_last_value,
                if (cpsHero) LiveFormat.cps(r.cps) else LiveFormat.doseRate(r.doseRateMicroSvH, state.display.doseRateUnit),
                if (cpsHero) stringResource(R.string.live_cps) else LiveFormat.doseRateUnit(r.doseRateMicroSvH, state.display.doseRateUnit),
                LiveFormat.age(state.nowWallMs - last),
            ),
            style = MaterialTheme.typography.labelLarge,
            color = content.copy(alpha = 0.9f),
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 6.dp),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun HeroCaption(text: String, color: Color) {
    Text(
        text,
        style = MaterialTheme.typography.headlineSmall,
        fontWeight = FontWeight.Bold,
        color = color,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(top = 10.dp),
        maxLines = 2,
    )
}

@Composable
private fun HeroSub(text: String, color: Color) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = color.copy(alpha = 0.8f),
        textAlign = TextAlign.Center,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
internal fun SimulatorBadge(modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.tertiary,
        contentColor = MaterialTheme.colorScheme.onTertiary,
    ) {
        Text(
            stringResource(R.string.live_simulator),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
        )
    }
}

@Composable
internal fun TrendIcon(trend: Trend, tint: Color, modifier: Modifier = Modifier) {
    val (icon, label) = when (trend) {
        Trend.RISING -> Icons.AutoMirrored.Rounded.TrendingUp to R.string.live_trend_rising
        Trend.FALLING -> Icons.AutoMirrored.Rounded.TrendingDown to R.string.live_trend_falling
        Trend.STEADY -> Icons.AutoMirrored.Rounded.TrendingFlat to R.string.live_trend_steady
    }
    Icon(icon, stringResource(label), modifier, tint = tint)
}

/** Big number sized from the hero diameter (not font scale), so it never overflows the shape. */
@Composable
private fun heroFontSize(value: String, heroSize: Dp): androidx.compose.ui.unit.TextUnit {
    // Up to 5 characters share one size, so the typical background (0.085 ↔ 0.12) never
    // changes the type size as the reading wobbles.
    val factor = when {
        value.length <= 5 -> 0.22f
        value.length == 6 -> 0.175f
        else -> 0.15f
    }
    // Sized in dp (font scale ignored): the number is already huge and must stay inside the shape.
    val density = LocalDensity.current
    return (heroSize.value * factor / density.fontScale).sp
}

private fun Color.luminanceIsDark() = (0.2126f * red + 0.7152f * green + 0.0722f * blue) < 0.5f

@Composable
/** The unit as read after the number: cs/sk take the genitive singular after a decimal ("0,25 mikrosievertu"). */
private fun spokenUnit(hero: HeroValue, unit: DoseRateUnit, fraction: Boolean): String = stringResource(
    when {
        hero == HeroValue.CPS -> if (fraction) R.string.live_unit_spoken_cps_fraction else R.string.live_unit_spoken_cps
        unit == DoseRateUnit.MICRO_SV_H -> if (fraction) R.string.live_unit_spoken_usvh_fraction else R.string.live_unit_spoken_usvh
        unit == DoseRateUnit.NANO_SV_H -> if (fraction) R.string.live_unit_spoken_nsvh_fraction else R.string.live_unit_spoken_nsvh
        else -> if (fraction) R.string.live_unit_spoken_urh_fraction else R.string.live_unit_spoken_urh
    },
)

/** What the screen reader last announced for the hero. */
private data class SpokenAnchor(
    val mode: HeroMode,
    val level: AlarmLevel,
    val hero: HeroValue,
    val value: Double,
    val ratio: Double?,
)

@Composable
private fun heroDescription(state: LiveUiState, a: SpokenAnchor, spokenUnit: String): String = when (a.mode) {
    HeroMode.VALUE -> {
        val v = if (a.hero == HeroValue.CPS) LiveFormat.spokenCps(a.value)
        else LiveFormat.spokenDoseRate(a.value, state.display.doseRateUnit)
        val base = stringResource(R.string.live_hero_desc, v, spokenUnit, stringResource(levelText(a.level)))
        base + (a.ratio?.takeIf { it.isFinite() }?.let { ", " + stringResource(R.string.live_hero_desc_ratio, LiveFormat.twoSig(it)) } ?: "")
    }
    // Stable texts only (no ticking ages or attempt counters), so the live region stays quiet.
    HeroMode.NO_DATA -> stringResource(R.string.live_no_data) + ", " + stringResource(R.string.live_connection_lost)
    HeroMode.RECONNECTING -> stringResource(R.string.live_reconnecting)
    HeroMode.CONNECTING -> stringResource(R.string.live_connecting) + (state.link.deviceName?.let { ", $it" } ?: "")
    HeroMode.WAITING -> stringResource(R.string.live_waiting)
    HeroMode.DISCONNECTED -> stringResource(R.string.live_not_connected)
}
