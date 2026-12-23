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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
import app.fieldtick.model.Trend
import app.fieldtick.wear.LiveStore
import app.fieldtick.wear.R
import app.fieldtick.wear.WatchPrefs
import app.fieldtick.wear.logic.Fmt
import app.fieldtick.wear.logic.Freshness
import app.fieldtick.wear.logic.FreshnessRules
import app.fieldtick.wear.logic.LogScale
import app.fieldtick.wear.logic.SparkWindow
import app.fieldtick.wearbridge.LiveFrame
import kotlinx.coroutines.delay
import kotlin.math.abs

private val ROCK_BLUE = Color(0xFF7FD3FF)
private val BURN_IN_X = intArrayOf(0, 3, -2, 4, -4, 1, -3, 2)
private val BURN_IN_Y = intArrayOf(0, -3, 2, 1, -4, 4, -1, -2)

/** Minute clock for ambient mode (the activity replaces the watch face while always-on). */
@Composable
private fun AmbientClock(tick: Long) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val text = remember(tick) {
        android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date())
    }
    Text(text, style = MaterialTheme.typography.labelMedium, color = Color.LightGray)
}

@Composable
fun LiveScreen(prefs: WatchPrefs) {
    val amb = LocalAmbient.current
    val surfacesContext = androidx.compose.ui.platform.LocalContext.current
    val latestLive by LiveStore.latest.collectAsStateWithLifecycle()
    val heroCps by prefs.heroCps.collectAsStateWithLifecycle()
    val window by prefs.sparkWindow.collectAsStateWithLifecycle()
    val reachableLive by LiveStore.phoneReachable.collectAsStateWithLifecycle()

    var nowLive by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(amb.ambient) {
        if (amb.ambient) return@LaunchedEffect
        while (true) {
            nowLive = SystemClock.elapsedRealtime()
            delay(1_000)
        }
    }
    // Ambient: freeze on the snapshot taken at the last ambient update (~1/min).
    val latest = if (amb.ambient) remember(amb.tick) { LiveStore.latest.value } else latestLive
    val reachable = if (amb.ambient) remember(amb.tick) { LiveStore.phoneReachable.value } else reachableLive
    // The newest frame may be younger than the 1-s ticker: never let "now" lag behind it.
    val now = if (amb.ambient) {
        remember(amb.tick) { SystemClock.elapsedRealtime() }
    } else {
        maxOf(nowLive, latest?.atElapsed ?: 0L)
    }

    val f = latest?.frame
    val age = latest?.let { now - it.atElapsed } ?: Long.MAX_VALUE
    val freshness = FreshnessRules.classify(f?.link, age, phoneReachable = reachable)
    val level = FreshnessRules.displayLevel(freshness, f?.alarm)
    val color = levelColor(level)
    val valueShown = freshness == Freshness.LIVE || freshness == Freshness.LAGGING

    val haptics = LocalHapticFeedback.current
    var rotaryAcc by remember { mutableFloatStateOf(0f) }

    // Burn-in protection: move everything (gauge included) a few dp each ambient update,
    // independently in x and y.
    val shiftX = if (amb.ambient && amb.burnInProtection) BURN_IN_X[(amb.tick % BURN_IN_X.size).toInt()] else 0
    val shiftY = if (amb.ambient && amb.burnInProtection) BURN_IN_Y[(amb.tick % BURN_IN_Y.size).toInt()] else 0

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
            Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            if (amb.ambient) AmbientClock(amb.tick)
            when {
                f == null -> Message(stringResource(R.string.live_waiting), stringResource(R.string.live_waiting_hint))
                freshness == Freshness.SESSION_ENDED -> Message(stringResource(R.string.live_session_ended), null)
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
                    Text(stringResource(R.string.live_phone_silent, Fmt.age(age)), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
                    Text(
                        stringResource(R.string.live_last_value, "${Fmt.doseRate(f.doseRateMicroSvH)} ${stringResource(R.string.unit_usvh)}"),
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
                        stringResource(R.string.live_last_value, "${Fmt.doseRate(f.doseRateMicroSvH)} ${stringResource(R.string.unit_usvh)}"),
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
                        if (!amb.ambient) {
                            // Recompose on every new sample (interactive mode only).
                            LiveStore.sparkVersion.collectAsStateWithLifecycle().value
                            SparkBlock(now, window, heroCps, color, f)
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun Message(title: String, hint: String?) {
    Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
    if (hint != null) {
        Spacer(Modifier.height(4.dp))
        Text(hint, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center, color = Color.LightGray)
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
    val heroText = if (heroCps) Fmt.cps(f.cps) else Fmt.doseRate(f.doseRateMicroSvH)
    val unit = stringResource(if (heroCps) R.string.unit_cps else R.string.unit_usvh)
    val trendCd = stringResource(
        when (f.trend) {
            Trend.RISING -> R.string.cd_trend_rising
            Trend.FALLING -> R.string.cd_trend_falling
            Trend.STEADY -> R.string.cd_trend_steady
        },
    )
    val heroCd = stringResource(if (heroCps) R.string.cd_hero_cps else R.string.cd_hero_dose, heroText) +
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
        BasicText(
            text = heroText,
            modifier = Modifier.width(140.dp).height(54.dp),
            style = TextStyle(
                color = heroColor,
                fontWeight = FontWeight.Black,
                textAlign = TextAlign.Center,
                drawStyle = if (ambient) Stroke(width = 2.5f) else null,
            ),
            maxLines = 1,
            autoSize = TextAutoSize.StepBased(minFontSize = 24.sp, maxFontSize = 50.sp, stepSize = 2.sp),
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(unit, style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.width(4.dp))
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
        Chip(
            text = Fmt.ratio(f.backgroundRatio),
            highlight = when {
                !f.backgroundRatio.isFinite() -> null
                f.backgroundRatio >= 10f -> levelColor(AlarmLevel.WARNING)
                f.backgroundRatio >= 3f -> levelColor(AlarmLevel.NOTICE)
                else -> null
            },
            ambient = ambient,
            cd = ratioCd,
        )
        Chip(
            text = Fmt.sigma(f.sigma),
            highlight = if (f.sigma.isFinite() && f.sigma >= 4f) levelColor(AlarmLevel.NOTICE) else null,
            ambient = ambient,
            cd = stringResource(R.string.cd_sigma, Fmt.sigma(f.sigma).removeSuffix("σ")),
        )
    }
    Spacer(Modifier.height(2.dp))
    val secondary = if (heroCps) {
        "${Fmt.doseRate(f.doseRateMicroSvH)} ${stringResource(R.string.unit_usvh)}"
    } else {
        "${Fmt.cps(f.cps)} ${stringResource(R.string.unit_cps)} ${Fmt.errPct(f.cpsErrPct)}".trim()
    }
    Text(secondary, style = MaterialTheme.typography.bodySmall, color = if (ambient) Color.LightGray else MaterialTheme.colorScheme.onSurfaceVariant)
    sparkline()
}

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
            color = if (highlight != null && !ambient) Color.Black else MaterialTheme.colorScheme.onSurface,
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
                Icon(painterResource(R.drawable.ic_record), contentDescription = stringResource(R.string.cd_recording), modifier = Modifier.size(10.dp), tint = if (ambient) Color.LightGray else Color(0xFFFF4040))
                Text(stringResource(R.string.rec), style = MaterialTheme.typography.labelSmall)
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
private fun SparkBlock(now: Long, window: SparkWindow, heroCps: Boolean, color: Color, f: LiveFrame) {
    val points = LiveStore.sparkWindow(now, window.ms)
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
            nowMs = now,
            windowMs = window.ms,
            useCps = heroCps,
            color = color,
            baseline = baseline,
            modifier = Modifier.width(96.dp).height(24.dp),
        )
        Text(label, style = MaterialTheme.typography.labelSmall, color = Color.Gray)
    }
}
