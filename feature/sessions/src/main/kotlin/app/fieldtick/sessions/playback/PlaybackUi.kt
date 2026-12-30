package app.fieldtick.sessions.playback

import androidx.compose.ui.graphics.luminance
import app.fieldtick.designsystem.LevelColors
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.connectedToggleButtonShapes
import app.fieldtick.designsystem.levelColor
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.sessions.R
import app.fieldtick.sessions.format.SessionFormat
import app.fieldtick.sessions.model.SessionsMapper
import app.fieldtick.sessions.ui.common.currentLocale
import app.fieldtick.sessions.ui.common.levelContentColor
import app.fieldtick.sessions.ui.common.levelIcon
import app.fieldtick.sessions.ui.common.tabular
import app.fieldtick.sessions.ui.theme.LocalDisplayZone
import kotlinx.coroutines.delay
import kotlin.math.abs

/** Distance between the slider's thumb centre and the track end: half the thumb width (see [PlaybackScrubber]). */
private val THUMB_SIZE = DpSize(4.dp, 40.dp)
private val TICK_ROW_HEIGHT = 48.dp

/** Time the cursor has to stay put before the readout is announced to screen readers. */
private const val ANNOUNCE_DELAY_MS = 500L

/**
 * The slider under the dose-rate chart, with the finds and alarms of the walk as ticks beneath it (tap a tick to jump to
 * it). Screen readers get the readout as the slider's state and "previous / next event" actions.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaybackScrubber(playback: SessionPlayback, modifier: Modifier = Modifier) {
    val data = playback.data
    val locale = currentLocale()
    val zone = LocalDisplayZone.current
    val sliderCd = stringResource(R.string.st_pb_slider_cd)
    val prev = stringResource(R.string.st_pb_prev_event)
    val next = stringResource(R.string.st_pb_next_event)
    val interaction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val settledMs = rememberSettledCursor(playback)
    val fraction = playback.cursorMs?.let { PlaybackMath.fraction(it, data.startMs, data.endMs) } ?: 0f
    Column(modifier.fillMaxWidth()) {
        Slider(
            value = fraction,
            onValueChange = {
                playback.scrubbing = true
                playback.seek(PlaybackMath.timeAt(it, data.startMs, data.endMs))
            },
            onValueChangeFinished = { playback.scrubbing = false },
            interactionSource = interaction,
            modifier = Modifier.fillMaxWidth().semantics {
                contentDescription = sliderCd
                stateDescription = SessionFormat.time(settledMs ?: data.startMs, locale, zone)
                customActions = listOf(
                    CustomAccessibilityAction(prev) { playback.stepEvent(forward = false) },
                    CustomAccessibilityAction(next) { playback.stepEvent(forward = true) },
                )
            },
        )
        TickRow(playback)
    }
}

/**
 * The marks themselves: a diamond per find, a level-coloured dot per alarm. Marks closer than 24 dp merge into one mark
 * with a count; each mark has a 48 dp touch target, and a tap on a merged mark steps through its events.
 */
@Composable
private fun TickRow(playback: SessionPlayback) {
    val data = playback.data
    val colors = MaterialTheme.colorScheme
    val tertiary = colors.tertiary
    val outline = colors.outline
    val badgeText = colors.onTertiary
    val alarmColors = remember(colors) { AlarmLevel.entries.associateWith { LevelColors.of(it, colors.surface.luminance() < 0.5f) } }
    val measurer = rememberTextMeasurer()
    val countStyle = MaterialTheme.typography.labelSmall.copy(color = badgeText, fontWeight = FontWeight.Bold)
    val density = LocalDensity.current
    var widthPx by remember { mutableIntStateOf(0) }
    val insetPx = with(density) { THUMB_SIZE.width.toPx() / 2 }
    val trackPx = (widthPx - 2 * insetPx).coerceAtLeast(1f)
    // The widest badge the longest possible count needs at the current font scale; marks are kept at least that far apart.
    val badgePadPx = with(density) { 8.dp.toPx() }
    val minBadgePx = with(density) { 20.dp.toPx() }
    val widestBadgePx = remember(data.ticks.size, countStyle, density) {
        val digits = data.ticks.size.toString().length
        maxOf(minBadgePx, measurer.measure("8".repeat(digits), countStyle).size.width + badgePadPx)
    }
    val minGapPx = PlaybackTicks.minGapPx(with(density) { 24.dp.toPx() }, widestBadgePx)
    val clusters = remember(data, trackPx, minGapPx) {
        PlaybackTicks.cluster(data.ticks, data.startMs, data.endMs, trackPx, minGapPx)
    }
    fun markX(c: TickCluster): Float {
        val w = if (c.count > 1) {
            maxOf(minBadgePx, measurer.measure(c.count.toString(), countStyle).size.width + badgePadPx)
        } else 0f
        return PlaybackTicks.clampCentre(
            insetPx + PlaybackMath.fraction(c.timeMs, data.startMs, data.endMs) * trackPx, w, widthPx.toFloat(),
        )
    }
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(TICK_ROW_HEIGHT)
            .onSizeChanged { widthPx = it.width }
            .pointerInput(clusters, trackPx) {
                detectTapGestures { pos ->
                    var best: TickCluster? = null
                    var bestDx = 24.dp.toPx() // half of the 48 dp target
                    for (c in clusters) {
                        val dx = abs(markX(c) - pos.x)
                        if (dx <= bestDx) { best = c; bestDx = dx }
                    }
                    best?.let { playback.jumpTo(it.tapTarget(playback.cursorMs).timeMs) }
                }
            },
    ) {
        val cy = size.height / 2
        val r = 5.dp.toPx()
        for (c in clusters) {
            val x = markX(c)
            if (c.count > 1) {
                val m = measurer.measure(c.count.toString(), countStyle)
                val bw = maxOf(minBadgePx, m.size.width + badgePadPx)
                val bh = maxOf(minBadgePx, minOf(m.size.height + 4.dp.toPx(), size.height))
                drawRoundRect(
                    if (c.hasAlarm) alarmColors[c.worstLevel] ?: outline else tertiary,
                    topLeft = Offset(x - bw / 2f, cy - bh / 2f), size = Size(bw, bh), cornerRadius = CornerRadius(bh / 2f),
                )
                drawText(m, topLeft = Offset(x - m.size.width / 2f, cy - m.size.height / 2f))
                continue
            }
            val tick = c.ticks.first()
            when (tick.kind) {
                PlaybackTickKind.FIND -> drawPath(
                    Path().apply { moveTo(x, cy - r); lineTo(x + r, cy); lineTo(x, cy + r); lineTo(x - r, cy); close() },
                    tertiary,
                )
                PlaybackTickKind.ALARM -> drawCircle(alarmColors[tick.level] ?: outline, r * 0.8f, Offset(x, cy))
            }
        }
    }
}

/** Play/pause, step between events and the speed chooser. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
fun PlaybackControls(playback: SessionPlayback, modifier: Modifier = Modifier) {
    val playing = playback.playing
    val speeds = PlaybackSpeed.entries
    val labels = listOf(
        stringResource(R.string.st_pb_speed_1), stringResource(R.string.st_pb_speed_10),
        stringResource(R.string.st_pb_speed_60), stringResource(R.string.st_pb_speed_fit),
    )
    val cds = listOf(
        stringResource(R.string.st_pb_speed_cd, labels[0]), stringResource(R.string.st_pb_speed_cd, labels[1]),
        stringResource(R.string.st_pb_speed_cd, labels[2]), stringResource(R.string.st_pb_speed_fit_cd),
    )
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            IconButton(onClick = { playback.stepEvent(forward = false) }) {
                Icon(Icons.Rounded.SkipPrevious, stringResource(R.string.st_pb_prev_event))
            }
            Button(
                onClick = { playback.togglePlay() },
                enabled = playback.data.isUsable,
                contentPadding = ButtonDefaults.ContentPadding,
            ) {
                Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, null, Modifier.size(ButtonDefaults.IconSize))
                Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                Text(stringResource(if (playing) R.string.st_pb_pause else R.string.st_pb_play), maxLines = 1)
            }
            IconButton(onClick = { playback.stepEvent(forward = true) }) {
                Icon(Icons.Rounded.SkipNext, stringResource(R.string.st_pb_next_event))
            }
        }
        val selected = speeds.indexOf(playback.speed)
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
        ) {
            speeds.forEachIndexed { i, s ->
                ToggleButton(
                    checked = selected == i,
                    onCheckedChange = { playback.chooseSpeed(s) },
                    shapes = connectedToggleButtonShapes(index = i, count = speeds.size, selectedIndex = selected),
                    modifier = Modifier
                        .weight(if (s == PlaybackSpeed.FIT_30S) 1.5f else 1f)
                        .heightIn(min = 40.dp)
                        .semantics { contentDescription = cds[i] },
                    contentPadding = ButtonDefaults.ExtraSmallContentPadding,
                ) { Text(labels[i], style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Clip) }
            }
        }
    }
}

/**
 * Time, dose rate (level colour), count rate, speed, elevation and distance from the start at the cursor. The text
 * updates on every frame, but screen readers are told only when the cursor has settled (a polite live region).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PlaybackReadout(
    playback: SessionPlayback,
    doseUnit: DoseRateUnit,
    modifier: Modifier = Modifier,
) {
    val data = playback.data
    val reading = playback.reading
    val locale = currentLocale()
    val zone = LocalDisplayZone.current
    // Announce only once the cursor has been still for a moment, not on every scrubbed frame.
    val announcedMs = rememberSettledCursor(playback)
    val labels = ReadoutLabels(
        time = stringResource(R.string.st_pb_time), dose = stringResource(R.string.st_pb_dose), cps = stringResource(R.string.st_pb_cps),
        speed = stringResource(R.string.st_pb_speed), elevation = stringResource(R.string.st_pb_elevation),
        distance = stringResource(R.string.st_pb_distance), notRecorded = stringResource(R.string.st_pb_not_recorded),
    )
    val announced = announcedMs?.let { data.index.readingAt(it) }
    val spoken = announced?.let { ReadoutText.spoken(it, labels, locale, zone, doseUnit) }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        shape = MaterialTheme.shapes.large,
        modifier = modifier.fillMaxWidth().semantics {
            // The visible cells change every frame; the spoken text follows the settled cursor only.
            contentDescription = spoken ?: ""
            liveRegion = LiveRegionMode.Polite
        },
    ) {
        if (reading == null) {
            Text(
                stringResource(R.string.st_pb_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp),
            )
            return@Surface
        }
        val level = SessionsMapper.levelOf(reading.doseMicroSvH, data.backgroundMicroSvH, data.alarms)
        val cells = ReadoutText.cells(reading, labels, locale, zone, doseUnit)
        BoxWithConstraints(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            val perRow = if (maxWidth >= 480.dp) 3 else 2
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                maxItemsInEachRow = perRow,
            ) {
                for (c in cells) {
                    Column(Modifier.weight(1f)) {
                        Text(c.label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (c.isDose) {
                                Icon(levelIcon(level), null, Modifier.size(16.dp), tint = levelContentColor(level))
                                Spacer(Modifier.size(4.dp))
                            }
                            Text(
                                c.value,
                                style = MaterialTheme.typography.titleMedium.tabular().copy(fontWeight = if (c.isDose) FontWeight.Bold else FontWeight.Normal),
                                color = if (c.isDose) levelContentColor(level) else if (c.missing) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Compact transport for the full-screen map: play/pause, the scrubber with its ticks, and the dose rate and speed at the
 * cursor. "Follow" appears after the user panned the map away from the marker.
 */
@Composable
fun PlaybackMapBar(playback: SessionPlayback, doseUnit: DoseRateUnit, modifier: Modifier = Modifier) {
    if (!playback.data.isUsable) return
    val locale = currentLocale()
    val zone = LocalDisplayZone.current
    val reading = playback.reading
    val playing = playback.playing
    val barCd = stringResource(R.string.st_pb_controls_cd)
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = MaterialTheme.shapes.extraLarge,
        tonalElevation = 3.dp,
        modifier = modifier.fillMaxWidth().semantics { contentDescription = barCd },
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                FilledIconButton(onClick = { playback.togglePlay() }) {
                    Icon(
                        if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        stringResource(if (playing) R.string.st_pb_pause else R.string.st_pb_play),
                    )
                }
                Spacer(Modifier.size(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        reading?.let { SessionFormat.time(it.timeMs, locale, zone) } ?: stringResource(R.string.st_pb_hint),
                        style = MaterialTheme.typography.labelLarge.tabular(),
                        maxLines = if (reading == null) 2 else 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (reading != null) {
                        Text(
                            listOf(
                                SessionFormat.doseRateWithUnit(reading.doseMicroSvH, locale, doseUnit),
                                SessionFormat.speed(reading.speedMps, locale),
                                SessionFormat.distance(reading.distanceM, locale),
                            ).joinToString(" · "),
                            style = MaterialTheme.typography.bodyMedium.tabular(),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                val speed = playback.speed
                FilledTonalButton(
                    onClick = { playback.chooseSpeed(PlaybackSpeed.entries[(speed.ordinal + 1) % PlaybackSpeed.entries.size]) },
                    contentPadding = ButtonDefaults.ExtraSmallContentPadding,
                    modifier = Modifier.heightIn(min = 40.dp),
                ) {
                    Text(
                        stringResource(
                            when (speed) {
                                PlaybackSpeed.X1 -> R.string.st_pb_speed_1
                                PlaybackSpeed.X10 -> R.string.st_pb_speed_10
                                PlaybackSpeed.X60 -> R.string.st_pb_speed_60
                                PlaybackSpeed.FIT_30S -> R.string.st_pb_speed_fit
                            },
                        ),
                        maxLines = 1,
                    )
                }
            }
            PlaybackScrubber(playback)
        }
    }
}

/** The cursor time once it has stopped moving (not scrubbing, not playing, still for [ANNOUNCE_DELAY_MS]); what screen readers get. */
@Composable
internal fun rememberSettledCursor(playback: SessionPlayback): Long? {
    var settled by remember { mutableStateOf(playback.cursorMs) }
    LaunchedEffect(playback.cursorMs, playback.scrubbing, playback.playing) {
        if (playback.scrubbing || playback.playing) return@LaunchedEffect
        delay(ANNOUNCE_DELAY_MS)
        settled = playback.cursorMs
    }
    return settled
}

/** Texts of the readout cells in one place, shared by the visible cells and the spoken summary (and unit-tested). */
internal data class ReadoutLabels(
    val time: String,
    val dose: String,
    val cps: String,
    val speed: String,
    val elevation: String,
    val distance: String,
    val notRecorded: String,
)

internal data class ReadoutCell(val label: String, val value: String, val isDose: Boolean = false, val missing: Boolean = false)

internal object ReadoutText {
    private const val NBSP = SessionFormat.NBSP

    fun cells(r: PlaybackReading, l: ReadoutLabels, locale: java.util.Locale, zone: java.time.ZoneId, unit: DoseRateUnit): List<ReadoutCell> = listOf(
        ReadoutCell(l.time, SessionFormat.time(r.timeMs, locale, zone)),
        ReadoutCell(l.dose, SessionFormat.doseRateWithUnit(r.doseMicroSvH, locale, unit), isDose = true),
        ReadoutCell(l.cps, SessionFormat.cps(r.cps, locale) + NBSP + "cps"),
        ReadoutCell(l.speed, SessionFormat.speed(r.speedMps, locale), missing = !r.speedMps.isFinite()),
        r.elevationM.let { e ->
            ReadoutCell(l.elevation, if (e.isFinite()) SessionFormat.elevation(e, locale) else l.notRecorded, missing = !e.isFinite())
        },
        ReadoutCell(l.distance, SessionFormat.distance(r.distanceM, locale), missing = !r.distanceM.isFinite()),
    )

    /** "14:05, Dose rate 0.23 μSv/h, Count rate 18 cps, …" — only what is known, so nothing is read as a dash. */
    fun spoken(r: PlaybackReading, l: ReadoutLabels, locale: java.util.Locale, zone: java.time.ZoneId, unit: DoseRateUnit): String =
        cells(r, l, locale, zone, unit).filterNot { it.missing && it.value == SessionFormat.DASH }.joinToString(", ") { c ->
            if (c.label == l.time) c.value else c.label + " " + c.value
        }
}
