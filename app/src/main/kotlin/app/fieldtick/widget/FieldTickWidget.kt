package app.fieldtick.widget

import android.content.Context
import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.components.CircleIconButton
import androidx.glance.appwidget.components.FilledButton
import androidx.glance.ButtonDefaults
import androidx.glance.appwidget.components.Scaffold
import androidx.glance.appwidget.provideContent
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import androidx.glance.color.ColorProvider
import app.fieldtick.R
import app.fieldtick.app
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.LevelPalette
import app.fieldtick.model.Trend
import java.util.Date
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow

/**
 * The FieldTick home-screen widget (Jetpack Glance, Material 3 with the wallpaper's dynamic colours).
 *
 * Sizes: 2x1 shows the hero value and the level shape; 2x2 and 3x2 add the status line (connection, elapsed time),
 * the trend arrow and the buttons (start/stop survey, mark find). The level is never colour alone: each level has
 * its own shape and a text label, like everywhere else in the app.
 *
 * It only draws the picture the survey service wrote ([WidgetStore]); see [WidgetPushPolicy] for when that happens.
 */
class FieldTickWidget : GlanceAppWidget() {
    override val sizeMode: SizeMode = SizeMode.Responsive(setOf(SMALL, MEDIUM, WIDE, EXTRA_WIDE))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val store = WidgetStore(context)
        val startNeedsApp = !SurveyShortcuts.canStartWithoutApp(context)
        provideContent {
            // Follow the store while this Glance session lives: a snapshot read once would keep showing "Survey 27 min"
            // and a live "Stop survey" button after the survey stopped (seen on the emulator launcher).
            val snapshot by remember(store) {
                callbackFlow {
                    trySend(store.read())
                    val handle = store.observe { trySend(store.read()) }
                    awaitClose { handle.close() }
                }
            }.collectAsState(store.read())
            GlanceTheme { WidgetContent(snapshot, System.currentTimeMillis(), startNeedsApp) }
        }
    }

    /** The picker preview on Android 15+: a believable running survey, drawn by the real layout. */
    override suspend fun providePreview(context: Context, widgetCategory: Int) {
        val now = System.currentTimeMillis()
        val sample = WidgetSnapshot(
            updatedAtWallMs = now,
            connection = WidgetConnection.LIVE,
            surveyRunning = true,
            surveyStartedWallMs = now - 12 * 60_000L,
            value = "0.12",
            unit = "μSv/h",
            level = AlarmLevel.NONE,
            trend = Trend.STEADY,
        )
        provideContent { GlanceTheme { WidgetContent(sample, now, startNeedsApp = false) } }
    }

    companion object {
        /** 2x1 */
        val SMALL = DpSize(110.dp, 40.dp)
        /** 2x2 */
        val MEDIUM = DpSize(110.dp, 110.dp)
        /** 3x2 */
        val WIDE = DpSize(180.dp, 110.dp)
        /** 4x2 and wider: the only size with room for labelled buttons ("Stop survey" needs about 140 dp each). */
        val EXTRA_WIDE = DpSize(360.dp, 110.dp)
    }
}

class FieldTickWidgetReceiver : androidx.glance.appwidget.GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = FieldTickWidget()
}

private val ButtonSize = 48.dp
private val CircleButtonSize = 44.dp

@Composable
internal fun WidgetContent(snapshot: WidgetSnapshot, nowWallMs: Long, startNeedsApp: Boolean) {
    val context = LocalContext.current
    val size = LocalSize.current
    val p = WidgetPresentation.of(snapshot, nowWallMs)
    val t = WidgetTexts.of(context, p)
    val openApp = actionStartActivity(SurveyShortcuts.openAppIntent(context))
    val compact = size.height < 90.dp

    Scaffold(
        backgroundColor = GlanceTheme.colors.widgetBackground,
        horizontalPadding = 8.dp,
        modifier = GlanceModifier.fillMaxSize().semantics { contentDescription = t.summary }.clickable(openApp),
    ) {
        if (compact) CompactBody(p, t) else FullBody(p, t, wide = size.width >= FieldTickWidget.EXTRA_WIDE.width, short = size.height < 130.dp, startNeedsApp = startNeedsApp)
    }
}

@Composable
private fun CompactBody(p: WidgetPresentation, t: WidgetTexts) {
    val narrow = LocalSize.current.width < 150.dp
    Row(GlanceModifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
        if (p.freshness != WidgetFreshness.IDLE) {
            LevelShape(p, 20.dp)
            Spacer(GlanceModifier.width(6.dp))
        }
        if (p.value != null) {
            if (narrow) {
                // Two cells (about 94 dp inside) have no room for the unit beside the value: it sits under it, smaller. The unit is always shown.
                Column {
                    ValueText(p, WidgetType.valueNarrow)
                    Text(p.unit.orEmpty(), style = secondary(WidgetType.unitNarrow), maxLines = 1)
                }
            } else {
                ValueText(p, WidgetType.valueCompact)
                Spacer(GlanceModifier.width(4.dp))
                Text(p.unit.orEmpty(), style = secondary(WidgetType.label), maxLines = 1)
            }
        } else {
            Text(t.status, style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = if (narrow) WidgetType.statusNarrow else WidgetType.status, fontWeight = FontWeight.Medium), maxLines = 2)
        }
    }
}

@Composable
private fun FullBody(p: WidgetPresentation, t: WidgetTexts, wide: Boolean, short: Boolean, startNeedsApp: Boolean) {
    // At 110 dp high (2x2, 3x2) the 48 dp buttons leave about 50 dp for the rest: the level and the status share one
    // line and the value gets what remains, so the hero number is never squeezed out.
    // The launcher rounds the widget's corners: the bottom row keeps clear of that curve by 29 % of its radius
    // (the distance a point on a circle of that radius sits inside its bounding corner).
    val inset = WidgetInsets.cornerInset(LocalContext.current)
    Column(GlanceModifier.fillMaxSize().padding(top = if (short) 4.dp else 8.dp, bottom = if (short) inset else maxOf(8.dp, inset))) {
        // No survey, no level: a green "Normal" beside "Not connected" would say the opposite of the status.
        if (p.freshness != WidgetFreshness.IDLE) Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            LevelShape(p, 16.dp)
            Spacer(GlanceModifier.width(6.dp))
            Text(t.level, style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = WidgetType.label, fontWeight = FontWeight.Medium), maxLines = 1)
            if (short && p.value != null && wide) {
                Spacer(GlanceModifier.width(8.dp))
                Text(t.status, style = secondary(WidgetType.label), maxLines = 1)
            }
        }
        Row(GlanceModifier.fillMaxWidth().defaultWeight(), verticalAlignment = Alignment.CenterVertically) {
            if (p.value != null) {
                ValueText(p, if (short) WidgetType.valueCompact else WidgetType.valueFull)
                Spacer(GlanceModifier.width(4.dp))
                Text(p.unit.orEmpty(), style = secondary(if (short) WidgetType.label else WidgetType.unitFull), maxLines = 1)
                p.trend?.takeIf { it != Trend.STEADY }?.let { trend ->
                    Spacer(GlanceModifier.width(4.dp))
                    Image(
                        provider = ImageProvider(if (trend == Trend.RISING) R.drawable.ic_widget_trend_up else R.drawable.ic_widget_trend_down),
                        contentDescription = LocalContext.current.getString(if (trend == Trend.RISING) R.string.widget_trend_rising else R.string.widget_trend_falling),
                        colorFilter = ColorFilter.tint(GlanceTheme.colors.onSurface),
                        modifier = GlanceModifier.size(20.dp),
                    )
                }
            } else {
                Text(t.status, style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = if (short) WidgetType.status else WidgetType.statusFull, fontWeight = FontWeight.Medium), maxLines = 2)
            }
        }
        if (p.value != null && !short) Text(t.status, style = secondary(WidgetType.label), maxLines = 1)
        Spacer(GlanceModifier.height(if (short) 2.dp else 6.dp))
        Buttons(p, wide, startNeedsApp)
    }
}

@Composable
private fun Buttons(p: WidgetPresentation, wide: Boolean, startNeedsApp: Boolean) {
    val context = LocalContext.current
    val running = p.freshness != WidgetFreshness.IDLE
    val toggleText = context.getString(if (running) R.string.widget_stop_survey else R.string.widget_start_survey)
    val toggleAction: Action = when {
        running -> actionRunCallback<StopSurveyAction>()
        startNeedsApp -> actionStartActivity(SurveyShortcuts.openAppIntent(context))
        else -> actionRunCallback<StartSurveyAction>()
    }
    val toggleIcon = ImageProvider(if (running) R.drawable.ic_widget_stop else R.drawable.ic_widget_play)
    val findText = context.getString(R.string.widget_mark_find)
    Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (wide) {
            FilledButton(
                text = toggleText, onClick = toggleAction, icon = toggleIcon,
                modifier = GlanceModifier.defaultWeight().height(ButtonSize), maxLines = 1,
            )
            Spacer(GlanceModifier.width(8.dp))
            FilledButton(
                text = findText, onClick = actionRunCallback<MarkFindAction>(), icon = ImageProvider(R.drawable.ic_widget_flag),
                enabled = p.canMarkFind, modifier = GlanceModifier.defaultWeight().height(ButtonSize), maxLines = 1,
                colors = ButtonDefaults.buttonColors(
                    backgroundColor = GlanceTheme.colors.secondaryContainer, contentColor = GlanceTheme.colors.onSecondaryContainer,
                ),
            )
        } else {
            // 2 x 44 dp + 6 dp fit the 94 dp inside a 2-cell widget (two 48 dp circles pushed the flag out of the frame).
            CircleIconButton(
                imageProvider = toggleIcon, contentDescription = toggleText, onClick = toggleAction,
                modifier = GlanceModifier.size(CircleButtonSize),
            )
            Spacer(GlanceModifier.width(6.dp))
            CircleIconButton(
                imageProvider = ImageProvider(R.drawable.ic_widget_flag), contentDescription = findText,
                onClick = actionRunCallback<MarkFindAction>(), enabled = p.canMarkFind,
                modifier = GlanceModifier.size(CircleButtonSize),
                backgroundColor = GlanceTheme.colors.secondaryContainer, contentColor = GlanceTheme.colors.onSecondaryContainer,
            )
        }
    }
}

@Composable
private fun ValueText(p: WidgetPresentation, size: androidx.compose.ui.unit.TextUnit) {
    // A value that is not live keeps its digits but loses emphasis: it is the last reading, not the current one.
    val color = if (p.freshness == WidgetFreshness.CURRENT && p.connection == WidgetConnection.LIVE) GlanceTheme.colors.onSurface
    else GlanceTheme.colors.onSurfaceVariant
    Text(p.value.orEmpty(), style = TextStyle(color = color, fontSize = size, fontWeight = FontWeight.Bold), maxLines = 1)
}

@Composable
private fun LevelShape(p: WidgetPresentation, size: androidx.compose.ui.unit.Dp) {
    val level = p.level
    Image(
        provider = ImageProvider(levelDrawable(level)),
        contentDescription = null,
        colorFilter = ColorFilter.tint(levelColor(level)),
        modifier = GlanceModifier.size(size),
    )
}

@Composable
private fun secondary(size: androidx.compose.ui.unit.TextUnit) =
    TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = size)

/** Level colours for the light and dark widget surface (shared [LevelPalette]). */
internal fun levelColor(level: AlarmLevel): ColorProvider = ColorProvider(
    day = Color(LevelPalette.color(level, LevelPalette.Variant.LIGHT)),
    night = Color(LevelPalette.color(level, LevelPalette.Variant.DARK)),
)

internal fun levelDrawable(level: AlarmLevel): Int = when (level) {
    AlarmLevel.NONE -> R.drawable.ic_widget_level_none
    AlarmLevel.NOTICE -> R.drawable.ic_widget_level_notice
    AlarmLevel.WARNING -> R.drawable.ic_widget_level_warning
    AlarmLevel.DANGER -> R.drawable.ic_widget_level_danger
    AlarmLevel.CONNECTION_LOST -> R.drawable.ic_widget_level_lost
}

/** The words of the widget for one [WidgetPresentation]; [summary] is the single description a screen reader speaks. */
internal data class WidgetTexts(val level: String, val status: String, val summary: String) {
    companion object {
        fun of(context: Context, p: WidgetPresentation): WidgetTexts {
            val level = context.getString(
                when (p.level) {
                    AlarmLevel.NONE -> R.string.widget_level_none
                    AlarmLevel.NOTICE -> R.string.widget_level_notice
                    AlarmLevel.WARNING -> R.string.widget_level_warning
                    AlarmLevel.DANGER -> R.string.widget_level_danger
                    AlarmLevel.CONNECTION_LOST -> R.string.widget_level_lost
                },
            )
            val lastAt = p.lastAtWallMs?.let { DateFormat.getTimeFormat(context).format(Date(it)) }
            val status = when {
                p.freshness == WidgetFreshness.IDLE -> context.getString(R.string.widget_not_connected)
                p.connection == WidgetConnection.CONNECTING -> context.getString(R.string.widget_connecting)
                p.connection == WidgetConnection.LOST -> lastAt?.let { context.getString(R.string.widget_last_reading, it) }
                    ?: context.getString(R.string.widget_connection_lost)
                p.connection == WidgetConnection.NO_DATA -> lastAt?.let { context.getString(R.string.widget_last_reading, it) }
                    ?: context.getString(R.string.widget_no_data)
                else -> elapsed(context, p.elapsedMinutes)
            }
            val value = if (p.value != null) "${p.value} ${p.unit.orEmpty()}".trim() else status
            // Nothing is running: "Not connected, Normal, Not connected" would read a level and the status twice.
            val summary = if (p.freshness == WidgetFreshness.IDLE) status else context.getString(R.string.widget_summary, value, level, status)
            return WidgetTexts(level, status, summary)
        }

        private fun elapsed(context: Context, minutes: Long?): String = when {
            minutes == null -> context.getString(R.string.widget_survey_running)
            minutes < 60 -> context.getString(R.string.widget_survey_elapsed_min, minutes.toInt())
            else -> context.getString(R.string.widget_survey_elapsed_hours, (minutes / 60).toInt(), (minutes % 60).toInt())
        }
    }
}

/** Padding that follows the launcher's rounded widget corners. */
internal object WidgetInsets {
    /** Corner radius assumed when the system does not publish one (before Android 12, or a launcher without it). */
    val DefaultRadius = 16.dp

    /** The system's app-widget background radius (API 31+), else [DefaultRadius]. */
    fun cornerRadius(context: android.content.Context): androidx.compose.ui.unit.Dp {
        val res = context.resources
        val id = res.getIdentifier("system_app_widget_background_radius", "dimen", "android")
        if (id == 0) return DefaultRadius
        return (res.getDimension(id) / res.displayMetrics.density).dp
    }

    /** `r·(1 − 1/√2)`, kept between 4 and 10 dp so a huge or missing radius never eats the 110 dp height. */
    fun inset(radius: androidx.compose.ui.unit.Dp): androidx.compose.ui.unit.Dp =
        (radius.value * 0.29f).coerceIn(4f, 10f).dp

    fun cornerInset(context: android.content.Context): androidx.compose.ui.unit.Dp = inset(cornerRadius(context))
}

/**
 * The widget's text sizes, named once (Glance has no Material typography to read from; the launcher scales sp itself). The
 * values are the ones the 2x1 to 4x2 layouts were fitted with, so change them together with the widget screenshots.
 */
private object WidgetType {
    /** The reading in a two-cell widget, where the unit sits under it. */
    val valueNarrow = 18.sp

    /** The reading beside its unit (compact widgets, and short full-size ones). */
    val valueCompact = 26.sp

    /** The reading in a full-height widget. */
    val valueFull = 34.sp

    /** The unit under the reading in a two-cell widget. */
    val unitNarrow = 9.sp

    /** The unit in a full-height widget. */
    val unitFull = 13.sp

    /** Level name, status line and the unit beside the reading. */
    val label = 12.sp

    /** The status as the only text (no reading yet): narrow compact, regular compact or short, and full height. */
    val statusNarrow = 13.sp
    val status = 16.sp
    val statusFull = 18.sp
}
