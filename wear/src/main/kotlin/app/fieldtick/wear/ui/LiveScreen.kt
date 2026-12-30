package app.fieldtick.wear.ui

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.annotation.DrawableRes
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.requestFocusOnHierarchyActive
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.LevelPalette
import app.fieldtick.model.Trend
import app.fieldtick.model.UnitFormat
import app.fieldtick.wear.LiveStore
import app.fieldtick.wear.R
import app.fieldtick.wear.WatchPrefs
import app.fieldtick.wear.logic.Fmt
import app.fieldtick.wear.logic.Quantity
import app.fieldtick.wear.logic.SurfaceFormat
import app.fieldtick.wear.logic.Freshness
import app.fieldtick.wear.logic.FreshnessRules
import app.fieldtick.wear.logic.LogScale
import app.fieldtick.wear.logic.SparkWindow
import app.fieldtick.wearbridge.LiveFrame
import kotlinx.coroutines.delay
import kotlin.math.abs

private val ROCK_BLUE = Color(0xFF7FD3FF)

@Composable
fun LiveScreen(prefs: WatchPrefs) {
    val amb = LocalAmbient.current
    val surfacesContext = androidx.compose.ui.platform.LocalContext.current
    // A new frame (1 Hz) recomposes the screen; the 1-s clock does not: it is read only by the freshness class (which
    // invalidates when the class changes), the "phone silent" age text and the sparkline drawing.
    val latestLiveState = LiveStore.latest.collectAsStateWithLifecycle()
    val heroCps by prefs.heroCps.collectAsStateWithLifecycle()
    val window by prefs.sparkWindow.collectAsStateWithLifecycle()
    val reachableLiveState = LiveStore.phoneReachable.collectAsStateWithLifecycle()

    var nowLive by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(amb.ambient) {
        if (amb.ambient) return@LaunchedEffect
        while (true) {
            nowLive = SystemClock.elapsedRealtime()
            delay(1_000)
        }
    }
    // Ambient: freeze on the snapshot taken at the last ambient update (~1/min); interactive frames are not even read.
    val latest = if (amb.ambient) remember(amb.tick) { LiveStore.latest.value } else latestLiveState.value
    val reachable = if (amb.ambient) remember(amb.tick) { LiveStore.phoneReachable.value } else reachableLiveState.value
    val ambientNow = if (amb.ambient) remember(amb.tick) { SystemClock.elapsedRealtime() } else 0L
    // The newest frame may be younger than the 1-s ticker: never let "now" lag behind it.
    val nowState = remember(amb.ambient, ambientNow, latest) {
        derivedStateOf { if (amb.ambient) ambientNow else maxOf(nowLive, latest?.atElapsed ?: 0L) }
    }

    val f = latest?.frame
    val freshness by remember(latest, reachable, nowState) {
        derivedStateOf {
            val now = nowState.value
            val age = latest?.let { now - it.atElapsed } ?: Long.MAX_VALUE
            val readingAge = latest?.let { now - it.readingSinceElapsed }
            FreshnessRules.classify(f?.link, age, phoneReachable = reachable, readingAgeMs = readingAge)
        }
    }
    val level = FreshnessRules.displayLevel(freshness, f?.alarm)
    val color = levelColor(level)
    val valueShown = freshness == Freshness.LIVE || freshness == Freshness.LAGGING

    val haptics = LocalHapticFeedback.current
    var rotaryAcc by remember { mutableFloatStateOf(0f) }

    // Burn-in protection: move everything (gauge included) a few dp each ambient update,
    // independently in x and y.
    val (shiftX, shiftY) = burnInShift(amb)

    val compact = isCompactScreen()
    val side = if (compact) 30.dp else 24.dp
    Box(
        Modifier
            .fillMaxSize()
            .offset(x = shiftX.dp, y = shiftY.dp)
            .onRotaryScrollEvent { e ->
                rotaryAcc += e.verticalScrollPixels
                if (abs(rotaryAcc) > 48f) {
                    val next = if (rotaryAcc > 0) window.next() else window.previous()
                    rotaryAcc = 0f
                    if (next != window) {
                        prefs.setSparkWindow(next)
                        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                    }
                }
                true
            }
            .requestFocusOnHierarchyActive()
            .focusable(),
        contentAlignment = Alignment.Center,
    ) {
        if (f != null && freshness != Freshness.SESSION_ENDED) {
            DoseGauge(
                fraction = if (valueShown) LogScale.DOSE_RATE.fraction(f.doseRateMicroSvH) else 0f,
                color = if (valueShown) color else Color.Gray,
                ambient = amb.ambient,
            )
            if (f.rockProgress >= 0f && !amb.ambient) RockRing(f.rockProgress)
        }
        Column(
            // Top padding keeps the content clear of the curved clock; small screens get more side room.
            Modifier.fillMaxSize().padding(start = side, end = side, top = 26.dp, bottom = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            when {
                f == null -> Message(R.drawable.ic_phone, stringResource(R.string.live_waiting), stringResource(R.string.live_waiting_hint))
                freshness == Freshness.SESSION_ENDED -> Message(
                    R.drawable.ic_check,
                    stringResource(R.string.live_session_ended),
                    if (f.sessionDoseMicroSv.isFinite()) {
                        stringResource(R.string.status_session_dose) + "\n${app.fieldtick.wear.logic.SurfaceFormat.dose(f.sessionDoseMicroSv)}"
                    } else {
                        null
                    },
                    stringResource(R.string.live_ended_hint),
                )
                freshness == Freshness.SILENT -> {
                    StatusRow(f, freshness, reachable, amb.ambient)
                    Text(
                        stringResource(R.string.live_no_data),
                        color = if (amb.ambient) Color.White else color,
                        fontSize = 28.sp,
                        fontWeight = FontWeight.Black,
                        textAlign = TextAlign.Center,
                        style = if (amb.ambient) TextStyle(drawStyle = Stroke(width = 2f)) else TextStyle.Default,
                    )
                    // The only text that changes with the clock: it alone recomposes every second.
                    PhoneSilentAge { nowState.value - latest.atElapsed }
                    Text(
                        stringResource(R.string.live_last_value, "${SurfaceFormat.rate(f.doseRateMicroSvH)}"),
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.Gray,
                    )
                }
                freshness == Freshness.DETECTOR_OFFLINE -> {
                    StatusRow(f, freshness, reachable, amb.ambient)
                    Text(
                        linkName(f.link),
                        color = if (amb.ambient) Color.White else levelColor(AlarmLevel.CONNECTION_LOST),
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        stringResource(R.string.live_last_value, "${SurfaceFormat.rate(f.doseRateMicroSvH)}"),
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.Gray,
                    )
                }
                else -> LiveValues(
                    f = f,
                    freshness = freshness,
                    reachable = reachable,
                    level = level,
                    heroCps = heroCps,
                    ambient = amb.ambient,
                    onToggleUnits = {
                        prefs.setHeroCps(!heroCps)
                        app.fieldtick.wear.surfaces.Surfaces.refreshAll(surfacesContext)
                        haptics.performHapticFeedback(HapticFeedbackType.ToggleOn)
                    },
                    sparkline = {
                        // At large font scales the enlarged hero/labels leave no room inside the circle and the
                        // sparkline is squeezed and clipped; the readable value matters more, so drop it there.
                        val roomy = androidx.compose.ui.platform.LocalDensity.current.fontScale < 1.2f
                        if (!amb.ambient && roomy) {
                            SparkBlock(nowState, window, heroCps, color, f)
                        }
                    },
                )
            }
        }
    }
}

/** Empty / ended state: a tonal icon badge, a title and up to two short lines. */
@Composable
private fun Message(@DrawableRes icon: Int, title: String, line: String?, hint: String? = null) {
    val amb = LocalAmbient.current.ambient
    // 40 mm round watches: a smaller badge leaves room for the whole hint (the Slovak one lost its last line).
    val compact = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp < 210
    Box(
        Modifier
            .size(if (compact) 32.dp else 44.dp)
            .background(if (amb) Color.Transparent else MaterialTheme.colorScheme.primaryContainer, CircleShape)
            .border(if (amb) 1.dp else 0.dp, if (amb) Color.Gray else Color.Transparent, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painterResource(icon), contentDescription = null, modifier = Modifier.size(if (compact) 18.dp else 24.dp),
            tint = if (amb) Color.White else MaterialTheme.colorScheme.onPrimaryContainer,
        )
    }
    Spacer(Modifier.height(if (compact) 4.dp else 8.dp))
    Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
    if (line != null) {
        Spacer(Modifier.height(2.dp))
        Text(line, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
    }
    if (hint != null) {
        Spacer(Modifier.height(4.dp))
        Text(hint, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun LiveValues(
    f: LiveFrame,
    freshness: Freshness,
    reachable: Boolean?,
    level: AlarmLevel,
    heroCps: Boolean,
    ambient: Boolean,
    onToggleUnits: () -> Unit,
    sparkline: @Composable () -> Unit,
) {
    val color = levelColor(level)
    val dim = freshness == Freshness.LAGGING
    val heroQty = if (heroCps) Quantity(Fmt.cps(f.cps), SurfaceFormat.UNIT_CPS) else SurfaceFormat.rate(f.doseRateMicroSvH)
    val heroText = heroQty.value
    val unit = heroQty.unit
    val trendCd = stringResource(
        when (f.trend) {
            Trend.RISING -> R.string.cd_trend_rising
            Trend.FALLING -> R.string.cd_trend_falling
            Trend.STEADY -> R.string.cd_trend_steady
        },
    )
    val heroCd = stringResource(if (heroCps) R.string.cd_hero_cps else R.string.cd_surf_rate, if (heroCps) heroText else heroQty.toString()) +
        ", " + trendCd + ". " + stringResource(R.string.cd_level, levelName(level))
    val switchLabel = stringResource(R.string.cd_switch_units)

    StatusRow(f, freshness, reachable, ambient)
    Column(
        Modifier
            .clickable(onClickLabel = switchLabel, onClick = onToggleUnits)
            .clearAndSetSemantics { contentDescription = heroCd },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val heroColor = when {
            ambient -> Color.White
            dim -> color.copy(alpha = 0.55f)
            else -> color
        }
        val compact = isCompactScreen()
        BasicText(
            text = heroText,
            modifier = Modifier.width(if (compact) 124.dp else 150.dp).height(if (compact) 46.dp else 56.dp),
            style = TextStyle(
                color = heroColor,
                fontWeight = FontWeight.Black,
                textAlign = TextAlign.Center,
                drawStyle = if (ambient) Stroke(width = 2.5f) else null,
            ),
            maxLines = 1,
            autoSize = TextAutoSize.StepBased(minFontSize = 24.sp, maxFontSize = if (compact) 42.sp else 52.sp, stepSize = 2.sp),
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            // Plain unit text, no container (tapping the value switches units; TalkBack announces it).
            Text(unit, style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.width(6.dp))
            Icon(
                painterResource(
                    when (f.trend) {
                        Trend.RISING -> R.drawable.ic_arrow_up
                        Trend.FALLING -> R.drawable.ic_arrow_down
                        Trend.STEADY -> R.drawable.ic_arrow_flat
                    },
                ),
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = if (ambient) Color.White else MaterialTheme.colorScheme.onSurface,
            )
        }
    }
    Spacer(Modifier.height(2.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        val ratioCd = stringResource(R.string.cd_ratio, Fmt.ratio(f.backgroundRatio).removePrefix("×"))
        // The chips are evidence for the alarm state: each is filled only while its own measure is elevated
        // (ratio >= 3x background, excess >= 4 sigma), and the fill is always the hero's current level colour
        // (yellow heads-up when no alarm is up), so the two chips and the ring never disagree.
        val evidence = if (level == AlarmLevel.WARNING || level == AlarmLevel.DANGER) levelColor(level) else levelColor(AlarmLevel.NOTICE)
        Chip(
            text = Fmt.ratio(f.backgroundRatio),
            highlight = if (f.backgroundRatio.isFinite() && f.backgroundRatio >= 3f) evidence else null,
            ambient = ambient,
            cd = ratioCd,
        )
        Chip(
            text = Fmt.sigma(f.sigma),
            highlight = if (f.sigma.isFinite() && f.sigma >= 4f) evidence else null,
            ambient = ambient,
            cd = stringResource(R.string.cd_sigma, Fmt.sigma(f.sigma).removeSuffix("σ")),
        )
    }
    Spacer(Modifier.height(2.dp))
    val secondary = if (heroCps) {
        SurfaceFormat.rate(f.doseRateMicroSvH).toString()
    } else {
        "${Fmt.cps(f.cps)} ${stringResource(R.string.unit_cps)} ${Fmt.errPct(f.cpsErrPct)}".trim()
    }
    Text(secondary, style = MaterialTheme.typography.bodySmall, color = if (ambient) Color.LightGray else MaterialTheme.colorScheme.onSurfaceVariant)
    sparkline()
}

/** Black or white, whichever reads better on [fill] (the level colours are fixed, see [onLevelColor]). */
private fun onColorFor(fill: Color): Color =
    if ((fill.luminance() + 0.05f) / 0.05f >= 1.05f / (fill.luminance() + 0.05f)) Color.Black else Color.White

@Composable
private fun Chip(text: String, highlight: Color?, ambient: Boolean, cd: String) {
    val shape = RoundedCornerShape(50)
    val mod = if (highlight != null && !ambient) {
        Modifier.background(highlight, shape)
    } else {
        Modifier.border(1.dp, if (ambient) Color.Gray else MaterialTheme.colorScheme.outline, shape)
    }
    Box(mod.padding(horizontal = 8.dp, vertical = 1.dp).clearAndSetSemantics { contentDescription = cd }) {
        Text(
            text,
            style = MaterialTheme.typography.labelMedium,
            color = if (highlight != null && !ambient) onColorFor(highlight) else MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun StatusRow(f: LiveFrame, freshness: Freshness, reachable: Boolean?, ambient: Boolean) {
    val phoneColor = when {
        ambient -> Color.LightGray
        freshness == Freshness.SILENT || reachable == false -> levelColor(AlarmLevel.CONNECTION_LOST)
        freshness == Freshness.LAGGING -> levelColor(AlarmLevel.NOTICE)
        else -> levelColor(AlarmLevel.NONE)
    }
    val phoneCd = stringResource(
        when {
            freshness == Freshness.SILENT || reachable == false -> R.string.cd_phone_lost
            freshness == Freshness.LAGGING -> R.string.cd_phone_lagging
            else -> R.string.cd_phone_ok
        },
    )
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Icon(painterResource(R.drawable.ic_phone), contentDescription = phoneCd, modifier = Modifier.size(14.dp), tint = phoneColor)
        if (f.deviceBatteryPct >= 0) {
            val low = f.deviceBatteryPct <= 20
            val battColor = if (low && !ambient) levelColor(AlarmLevel.WARNING) else MaterialTheme.colorScheme.onSurfaceVariant
            val battCd = stringResource(R.string.cd_battery, f.deviceBatteryPct)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.clearAndSetSemantics { contentDescription = battCd },
            ) {
                Icon(painterResource(R.drawable.ic_battery), contentDescription = null, modifier = Modifier.size(14.dp), tint = battColor)
                Text("${f.deviceBatteryPct}%", style = MaterialTheme.typography.labelSmall, color = battColor)
            }
        }
        if (f.muted) {
            Icon(painterResource(R.drawable.ic_volume_off), contentDescription = stringResource(R.string.cd_muted), modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (f.recording) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_record), contentDescription = stringResource(R.string.cd_recording), modifier = Modifier.size(10.dp), tint = if (ambient) Color.LightGray else Color(LevelPalette.color(AlarmLevel.DANGER, LevelPalette.Variant.ON_BLACK)))
                // Small watches: the red dot alone (the label would touch the rock ring).
                if (!isCompactScreen()) Text(stringResource(R.string.rec), style = MaterialTheme.typography.labelSmall)
            }
        }
        if (f.rockProgress >= 0f && ambient) {
            Text(
                stringResource(R.string.rock_progress, (f.rockProgress * 100).toInt().coerceIn(0, 100)),
                style = MaterialTheme.typography.labelSmall,
                color = if (ambient) Color.LightGray else ROCK_BLUE,
            )
        }
    }
}

@Composable
private fun PhoneSilentAge(ageMs: () -> Long) {
    Text(stringResource(R.string.live_phone_silent, UnitFormat.age(ageMs())), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
}

@Composable
private fun SparkBlock(now: State<Long>, window: SparkWindow, heroCps: Boolean, color: Color, f: LiveFrame) {
    // Re-read the buffer only when a sample arrives (interactive mode only), a little further back than the window;
    // the sparkline cuts the exact window at draw time, so the 1-s clock only redraws it.
    val version by LiveStore.sparkVersion.collectAsStateWithLifecycle()
    val points = remember(version, window) {
        LiveStore.sparkSince(SystemClock.elapsedRealtime() - window.ms - SPARK_FETCH_SLACK_MS)
    }
    val label = stringResource(
        when (window) {
            SparkWindow.S30 -> R.string.spark_30s
            SparkWindow.S60 -> R.string.spark_60s
            SparkWindow.M5 -> R.string.spark_5m
        },
    )
    val baseline = if (!heroCps && f.backgroundRatio.isFinite() && f.backgroundRatio > 0f) {
        f.doseRateMicroSvH / f.backgroundRatio
    } else if (heroCps && f.backgroundRatio.isFinite() && f.backgroundRatio > 0f) {
        f.cps / f.backgroundRatio
    } else {
        null
    }
    val cd = stringResource(R.string.cd_sparkline, label)
    Spacer(Modifier.height(4.dp))
    Row(
        Modifier.clearAndSetSemantics { contentDescription = cd },
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Sparkline(
            points = points,
            nowMs = { now.value },
            windowMs = window.ms,
            useCps = heroCps,
            color = color,
            baseline = baseline,
            modifier = Modifier.width(if (isCompactScreen()) 76.dp else 96.dp).height(if (isCompactScreen()) 20.dp else 24.dp),
        )
        // The window is announced by the crown haptic; on small screens the label would touch the gauge.
        if (!isCompactScreen()) Text(label, style = MaterialTheme.typography.labelSmall, color = Color.Gray)
    }
}

/** How much older than the window the sparkline buffer is read (the clock state may trail the wall clock by < 1 s). */
private const val SPARK_FETCH_SLACK_MS = 5_000L

/** Small round watches (< 210 dp, e.g. 40 mm): tighter hero and sparkline so nothing touches the gauge. */
@Composable
private fun isCompactScreen(): Boolean = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp < 210
