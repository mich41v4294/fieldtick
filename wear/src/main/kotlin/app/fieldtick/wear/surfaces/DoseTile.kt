package app.fieldtick.wear.surfaces

import android.content.ComponentName
import android.content.Context
import android.text.format.DateFormat
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.DimensionBuilders.wrap
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.LayoutElementBuilders.LayoutElement
import androidx.wear.protolayout.ModifiersBuilders.Clickable
import androidx.wear.protolayout.layout.box
import androidx.wear.protolayout.layout.column
import androidx.wear.protolayout.layout.imageResource
import androidx.wear.protolayout.layout.androidImageResource
import androidx.wear.protolayout.layout.row
import androidx.wear.protolayout.layout.spacer
import androidx.wear.protolayout.material3.ButtonColors
import androidx.wear.protolayout.material3.MaterialScope
import androidx.wear.protolayout.material3.materialScopeWithResources
import androidx.wear.protolayout.DeviceParametersBuilders.DeviceParameters
import androidx.wear.protolayout.ProtoLayoutScope
import androidx.wear.protolayout.material3.ProgressIndicatorColors
import androidx.wear.protolayout.material3.Typography
import androidx.wear.protolayout.material3.circularProgressIndicator
import androidx.wear.protolayout.material3.icon
import androidx.wear.protolayout.material3.iconButton
import androidx.wear.protolayout.material3.iconEdgeButton
import androidx.wear.protolayout.material3.primaryLayout
import androidx.wear.protolayout.material3.text
import androidx.wear.protolayout.modifiers.LayoutModifier
import androidx.wear.protolayout.modifiers.clickable
import androidx.wear.protolayout.modifiers.contentDescription
import androidx.wear.protolayout.modifiers.loadAction
import androidx.wear.protolayout.types.argb
import androidx.wear.protolayout.types.layoutString
import androidx.wear.tiles.TileBuilders.Tile
import androidx.wear.tiles.tile
import androidx.wear.tiles.timeline
import androidx.wear.tiles.timelineEntry
import androidx.wear.protolayout.TimelineBuilders.TimeInterval
import app.fieldtick.model.AlarmLevel
import app.fieldtick.wear.R
import app.fieldtick.wear.WatchActivity
import app.fieldtick.wear.WatchNotifications
import app.fieldtick.wear.logic.Fmt
import app.fieldtick.wear.logic.GaugeGeometry
import app.fieldtick.wear.logic.SurfaceFormat
import app.fieldtick.wear.logic.SurfaceModel
import app.fieldtick.wear.logic.SurfaceRules
import app.fieldtick.wear.logic.SurfaceStatus
import app.fieldtick.wear.logic.TileClicks
import app.fieldtick.wearbridge.WatchAction
import java.util.Date
import kotlin.time.Duration.Companion.seconds

/**
 * The FieldTick tile (ProtoLayout Material 3 Expressive):
 *
 * ```
 *        ╭─ log gauge (level colour) ─╮
 *            Live · ×1.4            ← status: Live / Delayed 8 s / No data since 14:32 / feedback after a tap
 *              0.124                ← hero in the watch app's unit, level colour
 *        µSv/h · 21.3 cps ±8%
 *    Session 0.42 µSv · Detector 118 µSv
 *          [🔊]      [☢]           ← Announce, open the app
 *         (   ⚑ Mark find   )      ← edge button (Open app when there is no session)
 * ```
 * A live layout is only valid until its data would be stale ([SurfaceModel.staleAtWallMs] + a grace for the
 * push interval); after that the renderer falls back to the stale layout on its own, with no wake-up needed.
 */
object DoseTile {
    /** How long past the stale point a pushed live tile may still show (≈ the tile push interval). */
    const val GRACE_MS = Surfaces.TILE_INTERVAL_MS

    /** Auto-refresh while a session is live: a safety net behind the pushes. Never faster than once a minute. */
    private val LIVE_FRESHNESS = 60.seconds


    /**
     * @param protoLayoutScope collects the icons used (the tile request's scope in the service).
     * @param dynamicTheme follow the system colour theme for chrome (level colours are always fixed).
     */
    fun tile(
        context: Context,
        device: DeviceParameters,
        protoLayoutScope: ProtoLayoutScope,
        m: SurfaceModel,
        feedback: TileFeedback?,
        nowWallMs: Long,
        nonce: Long,
        dynamicTheme: Boolean = true,
    ): Tile {
        fun layoutFor(model: SurfaceModel, fb: TileFeedback?) =
            materialScopeWithResources(context, protoLayoutScope, device, allowDynamicTheme = dynamicTheme) { layout(model, fb, nonce) }
        val staleAt = m.staleAtWallMs
        return if (staleAt == null) {
            tile(timeline(timelineEntry(layoutFor(m, feedback))), freshness = null)
        } else {
            val until = staleAt + GRACE_MS
            val live = timelineEntry(
                layoutFor(m, feedback),
                TimeInterval.Builder().setStartMillis(nowWallMs.coerceAtMost(until - 1)).setEndMillis(until).build(),
            )
            // No validity = the fallback once the live entry has expired.
            val stale = timelineEntry(layoutFor(m.asStale(), null))
            tile(timeline(live, stale), freshness = LIVE_FRESHNESS)
        }
    }

    fun MaterialScope.layout(m: SurfaceModel, feedback: TileFeedback?, nonce: Long): LayoutElement {
        val levelArgb = WatchNotifications.levelArgb(m.level)
        val sessionOn = m.status == SurfaceStatus.LIVE || m.status == SurfaceStatus.LAGGING || m.status == SurfaceStatus.DETECTOR_OFFLINE
        val content = primaryLayout(
            titleSlot = { statusText(m, feedback) },
            mainSlot = { main(m, levelArgb, nonce, sessionOn) },
            bottomSlot = {
                if (sessionOn) {
                    iconEdgeButton(
                        onClick = actionClickable(WatchAction.MARK_FIND, nonce),
                        modifier = LayoutModifier.contentDescription(context.getString(R.string.action_mark_find)),
                        colors = ButtonColors(containerColor = levelArgb.argb, iconColor = onLevel(m.level).argb),
                    ) { icon(imageResource(androidImageResource(R.drawable.ic_flag))) }
                } else {
                    iconEdgeButton(
                        onClick = openAppClickable(context),
                        modifier = LayoutModifier.contentDescription(context.getString(R.string.tile_open_app)),
                    ) { icon(imageResource(androidImageResource(R.drawable.ic_stat_radiation))) }
                }
            },
        )
        // Same two-arc gauge as the watch app (GaugeGeometry): the top is left free for the status line, the
        // bottom for the edge button. ProtoLayout angles start at 12 o'clock (Compose's + 90°).
        val fraction = if (m.showsRate) SurfaceRules.gaugeFraction(m.doseRate).coerceAtLeast(0.02f) else 0f
        val arcs = GaugeGeometry.arcs
        val total = GaugeGeometry.totalSweep
        var left = fraction * total
        val indicators = arcs.map { arc ->
            // A full 1.0 renders as an empty arc (wraps to 0) in the tile renderer: stop just short of it.
            val part = (left / arc.sweep).coerceIn(0f, 0.999f)
            left -= arc.sweep
            circularProgressIndicator(
                staticProgress = part,
                startAngleDegrees = arc.start + 90f,
                endAngleDegrees = arc.start + arc.sweep + 90f,
                strokeWidth = 6f,
                // No reading: plain track (no level-coloured cap suggesting a value).
                colors = ProgressIndicatorColors(
                    indicatorColor = if (m.showsRate && part > 0f) levelArgb.argb else colorScheme.surfaceContainerHigh,
                    trackColor = colorScheme.surfaceContainerHigh,
                ),
                // Explicit: inside a Box the default expand() collapses to the indicator's minimum size.
                size = dp(deviceConfiguration.screenWidthDp.toFloat()),
            )
        }
        return box(*indicators.toTypedArray(), content, width = expand(), height = expand())
    }

    private fun MaterialScope.statusText(m: SurfaceModel, feedback: TileFeedback?): LayoutElement {
        val (s, color) = when {
            feedback != null -> context.getString(feedback.textRes) to colorScheme.primary
            m.status == SurfaceStatus.LIVE -> {
                val ratio = if (m.ratio.isFinite()) " · " + Fmt.ratio(m.ratio) else ""
                val level = if (m.level != AlarmLevel.NONE) levelName(m.level) else context.getString(R.string.tile_live) + ratio
                level to if (m.level != AlarmLevel.NONE) WatchNotifications.levelArgb(m.level).argb else colorScheme.onSurfaceVariant
            }
            m.status == SurfaceStatus.LAGGING ->
                context.getString(R.string.tile_lagging, Fmt.age(m.ageMs)) to colorScheme.onSurfaceVariant
            m.status == SurfaceStatus.DETECTOR_OFFLINE -> context.getString(R.string.surf_detector_offline) to colorScheme.error
            m.status == SurfaceStatus.STALE ->
                context.getString(R.string.tile_no_data_since, clock(m.receivedWallMs)) to
                    WatchNotifications.levelArgb(AlarmLevel.CONNECTION_LOST).argb
            m.status == SurfaceStatus.ENDED -> context.getString(R.string.tile_ended_at, clock(m.receivedWallMs)) to colorScheme.onSurfaceVariant
            else -> context.getString(R.string.tile_no_session) to colorScheme.onSurfaceVariant
        }
        return text(s.layoutString, typography = Typography.LABEL_SMALL, color = color, maxLines = 1)
    }

    private fun MaterialScope.main(m: SurfaceModel, levelArgb: Int, nonce: Long, sessionOn: Boolean): LayoutElement {
        val hero = SurfaceFormat.hero(m)
        val sub = when {
            m.showsRate -> if (m.heroCps) "${hero.unit} · ${SurfaceFormat.secondary(m)}" else "${hero.unit} · ${SurfaceFormat.cpsWithError(m)}"
            m.status == SurfaceStatus.NO_DATA -> context.getString(R.string.tile_start_hint)
            else -> hero.unit
        }
        val heroColor = if (m.showsRate) levelArgb.argb else colorScheme.onSurfaceVariant
        val doses = doseLine(m)
        val children = buildList {
            add(
                text(
                    (if (m.showsRate) hero.value else ComplicationFactory.DASH).layoutString,
                    typography = Typography.NUMERAL_MEDIUM, color = heroColor, maxLines = 1,
                ),
            )
            add(text(sub.layoutString, typography = Typography.BODY_SMALL, color = colorScheme.onSurfaceVariant, maxLines = 2))
            if (doses != null) {
                add(spacer(height = dp(2f)))
                add(text(doses.layoutString, typography = Typography.BODY_EXTRA_SMALL, color = colorScheme.onSurface, maxLines = 2))
            }
            // Announce needs a phone in a session; without one the edge button already opens the app.
            if (sessionOn) {
                add(spacer(height = dp(4f)))
                add(
                    row(
                        iconButton(
                            onClick = actionClickable(WatchAction.ANNOUNCE, nonce),
                            modifier = LayoutModifier.contentDescription(context.getString(R.string.action_announce)),
                            iconContent = { icon(imageResource(androidImageResource(R.drawable.ic_volume_up))) },
                            width = dp(BUTTON_DP), height = dp(BUTTON_DP),
                        ),
                        spacer(width = dp(8f)),
                        iconButton(
                            onClick = openAppClickable(context),
                            modifier = LayoutModifier.contentDescription(context.getString(R.string.tile_open_app)),
                            iconContent = { icon(imageResource(androidImageResource(R.drawable.ic_stat_radiation))) },
                            width = dp(BUTTON_DP), height = dp(BUTTON_DP),
                            colors = ButtonColors(
                                containerColor = colorScheme.surfaceContainerHigh,
                                iconColor = colorScheme.onSurface,
                            ),
                        ),
                    ),
                )
            }
        }
        return column(
            *children.toTypedArray(),
            width = expand(), height = wrap(),
            horizontalAlignment = LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER,
        )
    }

    /** "Session 0.42 µSv · Detector 118 µSv" (whatever is known), or null. */
    private fun MaterialScope.doseLine(m: SurfaceModel): String? {
        val parts = buildList {
            if (m.hasSessionDose) add(context.getString(R.string.tile_session) + " " + SurfaceFormat.dose(m.sessionDose))
            if (m.deviceDose.isFinite() && m.deviceDose >= 0f) add(context.getString(R.string.tile_detector) + " " + SurfaceFormat.dose(m.deviceDose))
        }
        return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }

    private fun MaterialScope.levelName(level: AlarmLevel): String = context.getString(
        when (level) {
            AlarmLevel.NONE -> R.string.level_none
            AlarmLevel.NOTICE -> R.string.level_notice
            AlarmLevel.WARNING -> R.string.level_warning
            AlarmLevel.DANGER -> R.string.level_danger
            AlarmLevel.CONNECTION_LOST -> R.string.level_connection_lost
        },
    )

    private fun MaterialScope.clock(wallMs: Long?): String =
        wallMs?.let { DateFormat.getTimeFormat(context).format(Date(it)) } ?: ComplicationFactory.DASH

    private fun onLevel(level: AlarmLevel): Int = if (level == AlarmLevel.DANGER) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()

    /** A tap that reloads the tile; [DoseTileService] reads the id and sends the action to the phone. */
    private fun actionClickable(action: WatchAction, nonce: Long): Clickable = clickable(loadAction(), TileClicks.id(action, nonce))

    fun openAppClickable(context: Context): Clickable = clickable(
        ActionBuilders.LaunchAction.Builder()
            .setAndroidActivity(
                ActionBuilders.AndroidActivity.Builder()
                    .setPackageName(context.packageName)
                    .setClassName(ComponentName(context, WatchActivity::class.java).className)
                    .build(),
            ).build(),
        TileClicks.OPEN,
    )

    private const val BUTTON_DP = 40f
}
