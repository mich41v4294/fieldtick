package app.fieldtick.wear.surfaces

import android.content.ComponentName
import android.content.Context
import android.text.format.DateFormat
import androidx.annotation.DrawableRes
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DeviceParametersBuilders.DeviceParameters
import androidx.wear.protolayout.DimensionBuilders.degrees
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.expression.ProtoLayoutExperimental
import androidx.wear.protolayout.DimensionBuilders.sp
import androidx.wear.protolayout.DimensionBuilders.wrap
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.LayoutElementBuilders.Arc
import androidx.wear.protolayout.LayoutElementBuilders.ArcLine
import androidx.wear.protolayout.LayoutElementBuilders.Box
import androidx.wear.protolayout.LayoutElementBuilders.Column
import androidx.wear.protolayout.LayoutElementBuilders.FontSetting
import androidx.wear.protolayout.LayoutElementBuilders.FontStyle
import androidx.wear.protolayout.LayoutElementBuilders.LayoutElement
import androidx.wear.protolayout.LayoutElementBuilders.Row
import androidx.wear.protolayout.LayoutElementBuilders.Spacer
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ModifiersBuilders.Clickable
import androidx.wear.protolayout.ProtoLayoutScope
import androidx.wear.protolayout.TimelineBuilders.TimeInterval
import androidx.wear.protolayout.TypeBuilders.StringLayoutConstraint
import androidx.wear.protolayout.expression.DynamicBuilders.DynamicInstant
import androidx.wear.protolayout.expression.DynamicBuilders.DynamicInt32
import androidx.wear.protolayout.expression.DynamicBuilders.DynamicString
import androidx.wear.protolayout.layout.androidImageResource
import androidx.wear.protolayout.layout.imageResource
import androidx.wear.protolayout.material3.ButtonColors
import androidx.wear.protolayout.material3.ColorScheme
import androidx.wear.protolayout.material3.MaterialScope
import androidx.wear.protolayout.material3.Typography
import androidx.wear.protolayout.material3.icon
import androidx.wear.protolayout.material3.iconButton
import androidx.wear.protolayout.material3.iconEdgeButton
import androidx.wear.protolayout.material3.materialScopeWithResources
import androidx.wear.protolayout.material3.text as m3Text
import androidx.wear.protolayout.types.LayoutColor
import androidx.wear.protolayout.modifiers.LayoutModifier
import androidx.wear.protolayout.modifiers.clickable
import androidx.wear.protolayout.modifiers.contentDescription
import androidx.wear.protolayout.modifiers.loadAction
import androidx.wear.protolayout.types.LayoutString
import androidx.wear.protolayout.types.argb
import androidx.wear.protolayout.types.layoutString
import androidx.wear.tiles.TileBuilders.Tile
import androidx.wear.tiles.tile
import androidx.wear.tiles.timeline
import androidx.wear.tiles.timelineEntry
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.LevelPalette
import app.fieldtick.model.Trend
import app.fieldtick.model.UnitFormat
import app.fieldtick.wear.R
import app.fieldtick.wear.WatchActivity
import app.fieldtick.wear.WatchNotifications
import app.fieldtick.wear.logic.Fmt
import app.fieldtick.wear.logic.GaugeGeometry
import app.fieldtick.wear.logic.LogScale
import app.fieldtick.wear.logic.SurfaceFormat
import app.fieldtick.wear.logic.SurfaceModel
import app.fieldtick.wear.logic.SurfaceRules
import app.fieldtick.wear.logic.SurfaceStatus
import app.fieldtick.wear.logic.TileClicks
import app.fieldtick.wear.ui.WatchPalette
import app.fieldtick.wearbridge.WatchAction
import java.time.ZoneId
import java.util.Date
import kotlin.time.Duration.Companion.seconds

/**
 * The FieldTick tile: the watch app's LIVE page in ProtoLayout (Material 3 Expressive), on pure black.
 *
 * ```
 *                 14:32                 ← clock (dynamic platform time: keeps ticking without tile updates)
 *        ╭─     ▯ ▮82% ● REC    ─╮       ← status row (phone link, detector battery, recording)
 *        │        0.124          │       ← hero in the watch app's unit and the level colour
 *        │       µSv/h ↑         │       ← plain unit + trend arrow (none when steady)
 *        │     (×1.4) (1.2σ)     │       ← background ratio / significance chips
 *        │     21.3 cps ±8%      │
 *         (🔊) Session 0.42 µSv (☢)      ← Announce · discreet doses · open the app
 *              Detector 118 µSv
 *           (     ⚑ Mark find    )      ← edge button (Open app when there is no session)
 * ```
 * The two-arc log gauge with its safety ticks ([GaugeGeometry], [LogScale.DOSE_TICKS]) runs round the edge in
 * the level colour, as in the app. A live layout is only valid until its data would be stale
 * ([SurfaceModel.staleAtWallMs] + a grace for the push interval); after that the renderer falls back to the stale
 * layout on its own, with no wake-up needed.
 */
object DoseTile {
    /** How long past the stale point a pushed live tile may still show (≈ the tile push interval). */
    const val GRACE_MS = Surfaces.TILE_INTERVAL_MS

    /** Auto-refresh while a session is live: a safety net behind the pushes. Never faster than once a minute. */
    private val LIVE_FRESHNESS = 60.seconds

    /**
     * @param protoLayoutScope collects the icons used (the tile request's scope in the service).
     * @param dynamicTheme ignored: the tile always uses the FieldTick brand palette ([colorScheme]).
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
            // Always the brand palette (the system's dynamic tint made the tile look like another app).
            materialScopeWithResources(context, protoLayoutScope, device, allowDynamicTheme = false, defaultColorScheme = colorScheme()) {
                layout(model, fb, nonce, nowWallMs)
            }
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

    /** The FieldTick brand scheme (shared with the Compose screens through [WatchPalette]). */
    fun colorScheme(): ColorScheme = ColorScheme(
        primary = WatchPalette.PRIMARY.argb, primaryDim = WatchPalette.PRIMARY_DIM.argb, onPrimary = WatchPalette.ON_PRIMARY.argb,
        primaryContainer = WatchPalette.PRIMARY_CONTAINER.argb, onPrimaryContainer = WatchPalette.ON_PRIMARY_CONTAINER.argb,
        secondary = WatchPalette.SECONDARY.argb, secondaryDim = WatchPalette.SECONDARY_DIM.argb, onSecondary = WatchPalette.ON_SECONDARY.argb,
        secondaryContainer = WatchPalette.SECONDARY_CONTAINER.argb, onSecondaryContainer = WatchPalette.ON_SECONDARY_CONTAINER.argb,
        tertiary = WatchPalette.TERTIARY.argb, tertiaryDim = WatchPalette.TERTIARY_DIM.argb, onTertiary = WatchPalette.ON_TERTIARY.argb,
        tertiaryContainer = WatchPalette.TERTIARY_CONTAINER.argb, onTertiaryContainer = WatchPalette.ON_TERTIARY_CONTAINER.argb,
        surfaceContainerLow = WatchPalette.SURFACE_LOW.argb, surfaceContainer = WatchPalette.SURFACE.argb,
        surfaceContainerHigh = WatchPalette.SURFACE_HIGH.argb,
        onSurface = WatchPalette.ON_SURFACE.argb, onSurfaceVariant = WatchPalette.ON_SURFACE_VARIANT.argb,
        outline = WatchPalette.OUTLINE.argb, outlineVariant = WatchPalette.OUTLINE_VARIANT.argb,
        background = BLACK.argb, onBackground = WatchPalette.ON_SURFACE.argb,
        error = WatchPalette.ERROR.argb, errorDim = WatchPalette.ERROR_DIM.argb, onError = WatchPalette.ON_ERROR.argb,
        errorContainer = WatchPalette.ERROR_CONTAINER.argb, onErrorContainer = WatchPalette.ON_ERROR_CONTAINER.argb,
    )

    /** Per-screen sizes (the app's LIVE page uses the same two steps: compact below 210 dp). */
    private class Dims(val widthDp: Int) {
        val compact = widthDp < 210
        val clockTop = if (compact) 2f else 4f
        val heroSp = if (compact) 36f else 48f
        val button = if (compact) 26f else 30f
        val edgeReserve = 46f
        val side = if (compact) 20f else 26f
        /** Vertical gaps around the chips row (none on small screens: every dp is needed there). */
        val gap = if (compact) 0f else 2f
    }

    fun MaterialScope.layout(m: SurfaceModel, feedback: TileFeedback?, nonce: Long, nowWallMs: Long = System.currentTimeMillis()): LayoutElement {
        val d = Dims(deviceConfiguration.screenWidthDp)
        val levelArgb = WatchNotifications.levelArgb(m.level)
        val sessionOn = m.status == SurfaceStatus.LIVE || m.status == SurfaceStatus.LAGGING || m.status == SurfaceStatus.DETECTOR_OFFLINE
        val root = Box.Builder().setWidth(expand()).setHeight(expand())
            .setModifiers(ModifiersBuilders.Modifiers.Builder().setBackground(background(BLACK)).build())
        // Same gauge as the app: shown while a session exists (grey track when there is no current value).
        if (m.status != SurfaceStatus.NO_DATA && m.status != SurfaceStatus.ENDED) {
            val color = if (m.showsRate) levelArgb else GREY
            val fraction = if (m.showsRate) SurfaceRules.gaugeFraction(m.doseRate).coerceAtLeast(0.02f) else 0f
            gauge(d, fraction, color).forEach { root.addContent(it) }
        }
        val content = Column.Builder().setWidth(expand()).setHeight(expand())
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .addContent(Spacer.Builder().setHeight(dp(d.clockTop)).build())
            .addContent(clock(nowWallMs))
            .addContent(
                Box.Builder().setWidth(expand()).setHeight(expand())
                    .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                    .setModifiers(ModifiersBuilders.Modifiers.Builder().setPadding(padding(start = d.side, end = d.side)).build())
                    .addContent(main(m, feedback, d, levelArgb, nonce, sessionOn))
                    .build(),
            )
            .addContent(Spacer.Builder().setHeight(dp(d.edgeReserve)).build())
            .build()
        root.addContent(content)
        root.addContent(
            Box.Builder().setWidth(expand()).setHeight(expand())
                .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_BOTTOM)
                .addContent(edgeButton(m, levelArgb, nonce, sessionOn))
                .build(),
        )
        return root.build()
    }

    // ---- Gauge ---------------------------------------------------------------------------------------------

    /**
     * The app's DoseGauge: two round-capped arcs (track = level colour at 22 %, fill = level colour, 10 dp, 3 dp
     * in from the edge) and white safety ticks across the stroke. ProtoLayout angles start at 12 o'clock.
     */
    private fun MaterialScope.gauge(d: Dims, fraction: Float, color: Int): List<LayoutElement> {
        val inset = 3f
        val stroke = 10f
        val track = (color and 0x00FFFFFF) or (0x38 shl 24)
        val out = mutableListOf<LayoutElement>()
        for (a in GaugeGeometry.arcs) out += arc(a.start + 90f, a.sweep, stroke, track, inset)
        if (fraction > 0f) for (a in GaugeGeometry.filled(fraction)) out += arc(a.start + 90f, a.sweep, stroke, color, inset)
        // Ticks: 2 dp wide, across the stroke and 3 dp beyond it (as drawn by the app).
        val radius = d.widthDp / 2f - inset - (stroke + 3f) / 2f
        val tickDeg = Math.toDegrees(2.0 / radius).toFloat()
        for (v in LogScale.DOSE_TICKS) {
            val angle = GaugeGeometry.angleAt(LogScale.DOSE_RATE.fraction(v)) + 90f
            out += Arc.Builder()
                .setAnchorAngle(degrees(angle))
                .setAnchorType(LayoutElementBuilders.ARC_ANCHOR_CENTER)
                .setModifiers(ModifiersBuilders.Modifiers.Builder().setPadding(padding(all = inset)).build())
                .addContent(
                    ArcLine.Builder().setLength(degrees(tickDeg)).setThickness(dp(stroke + 3f))
                        .setColor(argb(TICK)).setStrokeCap(LayoutElementBuilders.STROKE_CAP_BUTT).build(),
                )
                .build()
        }
        return out
    }

    private fun arc(start: Float, sweep: Float, stroke: Float, color: Int, inset: Float): LayoutElement =
        Arc.Builder()
            .setAnchorAngle(degrees(start))
            .setAnchorType(LayoutElementBuilders.ARC_ANCHOR_START)
            .setModifiers(ModifiersBuilders.Modifiers.Builder().setPadding(padding(all = inset)).build())
            .addContent(
                ArcLine.Builder().setLength(degrees(sweep)).setThickness(dp(stroke)).setColor(argb(color))
                    .setStrokeCap(LayoutElementBuilders.STROKE_CAP_ROUND).build(),
            )
            .build()

    // ---- Clock ---------------------------------------------------------------------------------------------

    /** Current time from the renderer's platform clock, so it stays right between tile updates. */
    private fun MaterialScope.clock(nowWallMs: Long): LayoutElement {
        val is24 = DateFormat.is24HourFormat(context)
        val zone = ZoneId.systemDefault()
        val now = DynamicInstant.platformTimeWithSecondsPrecision()
        val rawHour = now.getHour(zone)
        val hour = if (is24) rawHour else DynamicInt32.onCondition(rawHour.rem(12).eq(0)).use(12).elseUse(rawHour.rem(12))
        val two = DynamicInt32.IntFormatter.Builder().setMinIntegerDigits(2).build()
        val dynamic: DynamicString = (if (is24) hour.format(two) else hour.format())
            .concat(DynamicString.constant(":"))
            .concat(now.getMinute(zone).format(two))
        // Same h:mm / HH:mm as the dynamic text (no AM/PM), for renderers without dynamic time.
        val fallback = java.time.format.DateTimeFormatter.ofPattern(if (is24) "HH:mm" else "h:mm", java.util.Locale.getDefault())
            .format(java.time.Instant.ofEpochMilli(nowWallMs).atZone(zone))
        return text(
            LayoutString(fallback, dynamic, StringLayoutConstraint.Builder("00:00").build()),
            typography = Typography.TITLE_SMALL,
            color = colorScheme.onSurface,
            maxLines = 1,
        )
    }

    // ---- Main block ----------------------------------------------------------------------------------------

    private fun MaterialScope.main(m: SurfaceModel, feedback: TileFeedback?, d: Dims, levelArgb: Int, nonce: Long, sessionOn: Boolean): LayoutElement {
        val col = Column.Builder().setWidth(expand()).setHeight(wrap())
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
        when (m.status) {
            SurfaceStatus.NO_DATA -> message(R.drawable.ic_phone, context.getString(R.string.live_waiting), null, context.getString(R.string.tile_start_hint))
                .forEach { col.addContent(it) }
            SurfaceStatus.ENDED -> message(
                R.drawable.ic_check,
                context.getString(R.string.tile_ended_at, clockText(m.receivedWallMs)),
                if (m.hasSessionDose) context.getString(R.string.tile_session) + " " + SurfaceFormat.dose(m.sessionDose) else null,
                // Small screens: the title already wraps; the hint would run into the edge button.
                if (d.compact) null else context.getString(R.string.live_ended_hint),
            ).forEach { col.addContent(it) }
            else -> {
                col.addContent(if (feedback != null) feedbackText(feedback) else statusRow(m, d))
                col.addContent(hero(m, d, levelArgb))
                when (m.status) {
                    SurfaceStatus.LIVE, SurfaceStatus.LAGGING -> {
                        col.addContent(unitRow(m))
                        col.addContent(spacer(h = d.gap))
                        // Announce and Open app either side of the chips (the widest free band inside the gauge).
                        col.addContent(actionRow(chips(m, d), d, nonce, sessionOn))
                        col.addContent(spacer(h = d.gap / 2))
                        col.addContent(secondaryLine(m))
                    }
                    else -> {
                        // No current value: why (offline / since when), between the buttons while the session runs.
                        val why = if (m.status == SurfaceStatus.DETECTOR_OFFLINE) {
                            context.getString(R.string.surf_detector_offline)
                        } else {
                            // STALE: the reading's age as an absolute time, so the pre-rendered fallback never goes wrong.
                            context.getString(R.string.tile_no_data_since, clockText(m.receivedWallMs))
                        }
                        col.addContent(spacer(h = 2f))
                        val whyText = text(
                            why.layoutString, typography = if (sessionOn) Typography.BODY_SMALL else Typography.BODY_MEDIUM,
                            color = WatchNotifications.levelArgb(AlarmLevel.CONNECTION_LOST).argb, maxLines = 2,
                        )
                        // Between the buttons the text gets a fixed width so it wraps instead of pushing them out.
                        val middle = if (sessionOn) {
                            Box.Builder().setWidth(dp(if (d.compact) 72f else 96f)).addContent(whyText).build()
                        } else {
                            whyText
                        }
                        col.addContent(actionRow(middle, d, nonce, sessionOn))
                        col.addContent(spacer(h = 2f))
                    }
                }
                // Not-live states keep the last session dose as their one secondary line.
                if (m.status != SurfaceStatus.LIVE && m.status != SurfaceStatus.LAGGING && m.hasSessionDose) col.addContent(secondaryLine(m))
            }
        }
        return col.build()
    }

    /** Waiting / ended: a tonal icon badge, a title and up to two short lines (the app's Message). */
    private fun MaterialScope.message(@DrawableRes iconRes: Int, title: String, line: String?, hint: String?): List<LayoutElement> = buildList {
        add(
            Box.Builder().setWidth(dp(40f)).setHeight(dp(40f))
                .setModifiers(ModifiersBuilders.Modifiers.Builder().setBackground(background(colorScheme.primaryContainer.staticArgb, radius = 20f)).build())
                .addContent(icon(imageResource(androidImageResource(iconRes)), width = dp(22f), height = dp(22f), tintColor = colorScheme.onPrimaryContainer))
                .build(),
        )
        add(spacer(h = 6f))
        add(text(title.layoutString, typography = Typography.TITLE_SMALL, color = colorScheme.onSurface, maxLines = 2))
        if (line != null) {
            add(spacer(h = 2f))
            add(text(line.layoutString, typography = Typography.BODY_MEDIUM, color = colorScheme.onSurface, maxLines = 1))
        }
        if (hint != null) {
            add(spacer(h = 3f))
            add(text(hint.layoutString, typography = Typography.BODY_SMALL, color = colorScheme.onSurfaceVariant, maxLines = 2))
        }
    }

    private fun MaterialScope.feedbackText(feedback: TileFeedback): LayoutElement =
        // Same height as the status row it stands in for, so nothing below moves.
        text(context.getString(feedback.textRes).layoutString, typography = Typography.LABEL_SMALL, color = colorScheme.primary, maxLines = 1)

    /** Phone link · detector battery · muted · ● REC, as in the app's status row. */
    private fun MaterialScope.statusRow(m: SurfaceModel, d: Dims): LayoutElement {
        val row = Row.Builder().setWidth(wrap()).setHeight(wrap()).setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
        val phoneLost = m.status == SurfaceStatus.STALE || m.phoneReachable == false
        val phoneColor = WatchNotifications.levelArgb(
            when {
                phoneLost -> AlarmLevel.CONNECTION_LOST
                m.status == SurfaceStatus.LAGGING -> AlarmLevel.NOTICE
                else -> AlarmLevel.NONE
            },
        )
        val phoneCd = context.getString(
            when {
                phoneLost -> R.string.cd_phone_lost
                m.status == SurfaceStatus.LAGGING -> R.string.cd_phone_lagging
                else -> R.string.cd_phone_ok
            },
        )
        row.addContent(glyph(R.drawable.ic_phone, 14f, phoneColor, phoneCd))
        // Lagging: how late the data is, next to the amber phone (the app only dims the value).
        if (m.status == SurfaceStatus.LAGGING) {
            row.addContent(spacer(w = 2f))
            row.addContent(text(UnitFormat.age(m.ageMs).layoutString, typography = Typography.LABEL_SMALL, color = phoneColor.argb, maxLines = 1))
        }
        if (m.batteryPct >= 0) {
            val low = m.batteryPct <= 20
            val c = if (low) WatchNotifications.levelArgb(AlarmLevel.WARNING) else colorScheme.onSurfaceVariant.staticArgb
            row.addContent(spacer(w = 4f))
            row.addContent(
                Row.Builder().setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                    .setModifiers(semantics(context.getString(R.string.cd_battery, m.batteryPct)))
                    .addContent(glyph(R.drawable.ic_battery, 14f, c, null))
                    .addContent(text("${m.batteryPct}%".layoutString, typography = Typography.LABEL_SMALL, color = c.argb, maxLines = 1))
                    .build(),
            )
        }
        if (m.muted) {
            row.addContent(spacer(w = 4f))
            row.addContent(glyph(R.drawable.ic_volume_off, 14f, colorScheme.onSurfaceVariant.staticArgb, context.getString(R.string.cd_muted)))
        }
        if (m.recording) {
            row.addContent(spacer(w = 4f))
            row.addContent(glyph(R.drawable.ic_record, 10f, REC_RED, context.getString(R.string.cd_recording)))
            // Small watches: the red dot alone (as in the app).
            if (!d.compact) row.addContent(text(context.getString(R.string.rec).layoutString, typography = Typography.LABEL_SMALL, color = colorScheme.onSurface, maxLines = 1))
        }
        return row.build()
    }

    /** The big value: Black weight, level colour (dimmed while lagging), "–" when there is no current value. */
    @androidx.annotation.OptIn(ProtoLayoutExperimental::class)
    private fun MaterialScope.hero(m: SurfaceModel, d: Dims, levelArgb: Int): LayoutElement {
        val hero = SurfaceFormat.hero(m)
        val value = if (m.showsRate) hero.value else ComplicationFactory.DASH
        val color = when {
            !m.showsRate && m.status == SurfaceStatus.STALE -> WatchNotifications.levelArgb(AlarmLevel.CONNECTION_LOST)
            !m.showsRate -> GREY
            m.status == SurfaceStatus.LAGGING -> (levelArgb and 0x00FFFFFF) or (0x8C shl 24)
            else -> levelArgb
        }
        // No auto-size in ProtoLayout: step down for long values (the app's step-based auto-size, 24..52 sp).
        val sp = when {
            value.length <= 5 -> d.heroSp
            value.length == 6 -> d.heroSp * 0.85f
            else -> d.heroSp * 0.72f
        } / deviceConfiguration.fontScale.coerceAtLeast(0.5f) // numerals don't scale with the font size (as in M3)
        val trend = context.getString(
            when (m.trend) {
                Trend.RISING -> R.string.cd_trend_rising
                Trend.FALLING -> R.string.cd_trend_falling
                Trend.STEADY -> R.string.cd_trend_steady
            },
        )
        val cd = if (m.showsRate) {
            context.getString(if (m.heroCps) R.string.cd_hero_cps else R.string.cd_surf_rate, if (m.heroCps) hero.value else hero.toString()) + ", " + trend + ". " +
                context.getString(R.string.cd_level, levelName(m.level))
        } else {
            context.getString(R.string.cd_surf_no_data)
        }
        return Box.Builder().setModifiers(semantics(cd))
            .addContent(
                LayoutElementBuilders.Text.Builder()
                    .setText(value)
                    .setMaxLines(1)
                    // Tight line box (the default adds ~30 % above and below the digits).
                    .setLineHeight(sp(sp * 0.92f))
                    .setFontStyle(
                        FontStyle.Builder().setSize(sp(sp)).setColor(argb(color))
                            // Matches the app's LIVE hero, which renders much lighter than a variable-font 700/900 (that looked far too heavy).
                            .setWeight(LayoutElementBuilders.FONT_WEIGHT_MEDIUM)
                            .setSettings(FontSetting.weight(620), FontSetting.tabularNum())
                            .build(),
                    )
                    .build(),
            )
            .build()
    }

    /** "µSv/h ↑": plain unit text (no container), trend arrow only when rising or falling. */
    private fun MaterialScope.unitRow(m: SurfaceModel): LayoutElement {
        val row = Row.Builder().setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .addContent(text(SurfaceFormat.hero(m).unit.layoutString, typography = Typography.TITLE_SMALL, color = colorScheme.onSurface, maxLines = 1))
        val arrow = when (m.trend) {
            Trend.RISING -> R.drawable.ic_arrow_up
            Trend.FALLING -> R.drawable.ic_arrow_down
            Trend.STEADY -> null
        }
        if (arrow != null) {
            row.addContent(spacer(w = 6f))
            row.addContent(glyph(arrow, 16f, colorScheme.onSurface.staticArgb, null))
        }
        return row.build()
    }

    /** ×background and σ chips: outlined pills, filled in a level colour when notable (the app's rules). */
    private fun MaterialScope.chips(m: SurfaceModel, d: Dims): LayoutElement {
        // Evidence chips, as in the app: filled only while their own measure is elevated (ratio >= 3x, excess >= 4 sigma),
        // always in the hero's level colour (yellow heads-up while no alarm is up), so they never disagree with it.
        val evidenceLevel = if (m.level == AlarmLevel.WARNING || m.level == AlarmLevel.DANGER) m.level else AlarmLevel.NOTICE
        val evidence = WatchNotifications.levelArgb(evidenceLevel)
        val ratioHighlight = if (m.ratio.isFinite() && m.ratio >= 3f) evidence else null
        val sigmaHighlight = if (m.sigma.isFinite() && m.sigma >= 4f) evidence else null
        return Row.Builder().setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .addContent(chip(Fmt.ratio(m.ratio), ratioHighlight, context.getString(R.string.cd_ratio, Fmt.ratio(m.ratio).removePrefix("×")), d, evidenceLevel))
            .addContent(spacer(w = if (d.compact) 4f else 6f))
            .addContent(chip(Fmt.sigma(m.sigma), sigmaHighlight, context.getString(R.string.cd_sigma, Fmt.sigma(m.sigma).removeSuffix("σ")), d, evidenceLevel))
            .build()
    }

    private fun MaterialScope.chip(label: String, highlight: Int?, cd: String, d: Dims, level: AlarmLevel): LayoutElement {
        val h = 20f
        val pad = if (d.compact) 6f else 8f
        val mods = ModifiersBuilders.Modifiers.Builder()
            .setPadding(padding(start = pad, end = pad))
            .setSemantics(ModifiersBuilders.Semantics.Builder().setContentDescription(cd).build())
        if (highlight != null) {
            mods.setBackground(background(highlight, radius = h / 2))
        } else {
            mods.setBackground(background(null, radius = h / 2))
            mods.setBorder(ModifiersBuilders.Border.Builder().setWidth(dp(1f)).setColor(argb(colorScheme.outline.staticArgb)).build())
        }
        return Box.Builder().setHeight(dp(h)).setWidth(wrap()).setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .setModifiers(mods.build())
            .addContent(text(label.layoutString, typography = Typography.LABEL_MEDIUM, color = (highlight?.let { onLevel(level) } ?: colorScheme.onSurface.staticArgb).argb, maxLines = 1))
            .build()
    }

    /** (🔊) [middle] (☢): Announce and Open app as circular buttons either side of [middle]. */
    private fun MaterialScope.actionRow(middle: LayoutElement, d: Dims, nonce: Long, sessionOn: Boolean): LayoutElement {
        // Announce needs a phone in a session; without one the edge button already opens the app.
        if (!sessionOn) return middle
        return Row.Builder().setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .addContent(
                circleButton(
                    actionClickable(WatchAction.ANNOUNCE, nonce), R.drawable.ic_volume_up, context.getString(R.string.action_announce), d,
                    ButtonColors(containerColor = colorScheme.primaryContainer, iconColor = colorScheme.onPrimaryContainer),
                ),
            )
            .addContent(spacer(w = 4f))
            .addContent(middle)
            .addContent(spacer(w = 4f))
            .addContent(
                circleButton(
                    openAppClickable(context), R.drawable.ic_stat_radiation, context.getString(R.string.tile_open_app), d,
                    ButtonColors(containerColor = colorScheme.surfaceContainerHigh, iconColor = colorScheme.onSurface),
                ),
            )
            .build()
    }

    /**
     * ONE secondary line under the chips (the tile is a fixed stack inside a round gauge, more lines run into the
     * edge button): the other unit and the session dose, "33.0 cps · 0.84 µSv", each at most three significant digits.
     * Without a session dose only the other unit (live) or nothing (not live).
     */
    private fun MaterialScope.secondaryLine(m: SurfaceModel): LayoutElement {
        val live = m.status == SurfaceStatus.LIVE || m.status == SurfaceStatus.LAGGING
        val parts = buildList {
            if (live) add(SurfaceFormat.secondary(m).toString())
            if (m.hasSessionDose) add(SurfaceFormat.dose(m.sessionDose).toString())
        }
        return text(parts.joinToString(" · ").layoutString, typography = Typography.BODY_SMALL, color = colorScheme.onSurfaceVariant, maxLines = 1)
    }

    private fun MaterialScope.circleButton(onClick: Clickable, @DrawableRes iconRes: Int, cd: String, d: Dims, colors: ButtonColors): LayoutElement =
        iconButton(
            onClick = onClick,
            modifier = LayoutModifier.contentDescription(cd),
            iconContent = { icon(imageResource(androidImageResource(iconRes)), width = dp(d.button * 0.55f), height = dp(d.button * 0.55f)) },
            width = dp(d.button), height = dp(d.button),
            shape = shapes.full,
            colors = colors,
        )

    /** Mark find (level colour) while a session runs, otherwise Open app. */
    private fun MaterialScope.edgeButton(m: SurfaceModel, levelArgb: Int, nonce: Long, sessionOn: Boolean): LayoutElement =
        if (sessionOn) {
            val container = if (m.showsRate) levelArgb else colorScheme.primary.staticArgb
            val content = if (m.showsRate) onLevel(m.level) else colorScheme.onPrimary.staticArgb
            iconEdgeButton(
                onClick = actionClickable(WatchAction.MARK_FIND, nonce),
                modifier = LayoutModifier.contentDescription(context.getString(R.string.action_mark_find)),
                colors = ButtonColors(containerColor = container.argb, iconColor = content.argb),
            ) { icon(imageResource(androidImageResource(R.drawable.ic_flag))) }
        } else {
            iconEdgeButton(
                onClick = openAppClickable(context),
                modifier = LayoutModifier.contentDescription(context.getString(R.string.tile_open_app)),
            ) { icon(imageResource(androidImageResource(R.drawable.ic_stat_radiation))) }
        }

    // ---- Helpers -------------------------------------------------------------------------------------------

    /**
     * Text that follows the user's font size only up to ~1.15x: this layout is a fixed-height stack inside a round
     * gauge, so at larger sizes the chips and lines would run into each other and under the edge button (the hero
     * is already locked, see [hero]). Beyond that the text keeps its default size.
     */
    private fun MaterialScope.text(text: LayoutString, typography: Int, color: LayoutColor, maxLines: Int): LayoutElement =
        m3Text(text, typography = typography, color = color, scalable = deviceConfiguration.fontScale <= 1.15f, maxLines = maxLines)

    private fun MaterialScope.glyph(@DrawableRes res: Int, size: Float, color: Int, cd: String?): LayoutElement =
        icon(imageResource(androidImageResource(res)), width = dp(size), height = dp(size), tintColor = color.argb)
            .let { if (cd == null) it else Box.Builder().setModifiers(semantics(cd)).addContent(it).build() }

    private fun spacer(w: Float = 0f, h: Float = 0f): LayoutElement =
        Spacer.Builder().apply { if (w > 0f) setWidth(dp(w)); if (h > 0f) setHeight(dp(h)) }.build()

    private fun padding(start: Float = 0f, end: Float = 0f, all: Float? = null): ModifiersBuilders.Padding =
        ModifiersBuilders.Padding.Builder().apply {
            if (all != null) setAll(dp(all)) else { setStart(dp(start)); setEnd(dp(end)) }
        }.build()

    private fun background(color: Int?, radius: Float = 0f): ModifiersBuilders.Background =
        ModifiersBuilders.Background.Builder().apply {
            if (color != null) setColor(argb(color))
            if (radius > 0f) setCorner(ModifiersBuilders.Corner.Builder().setRadius(dp(radius)).build())
        }.build()

    private fun semantics(cd: String): ModifiersBuilders.Modifiers =
        ModifiersBuilders.Modifiers.Builder().setSemantics(ModifiersBuilders.Semantics.Builder().setContentDescription(cd).build()).build()

    private fun MaterialScope.levelName(level: AlarmLevel): String = context.getString(
        when (level) {
            AlarmLevel.NONE -> R.string.level_none
            AlarmLevel.NOTICE -> R.string.level_notice
            AlarmLevel.WARNING -> R.string.level_warning
            AlarmLevel.DANGER -> R.string.level_danger
            AlarmLevel.CONNECTION_LOST -> R.string.level_connection_lost
        },
    )

    private fun MaterialScope.clockText(wallMs: Long?): String =
        wallMs?.let { DateFormat.getTimeFormat(context).format(Date(it)) } ?: ComplicationFactory.DASH

    private fun onLevel(level: AlarmLevel): Int = if (level == AlarmLevel.DANGER) WHITE else BLACK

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

    private const val BLACK = 0xFF000000.toInt()
    private const val WHITE = 0xFFFFFFFF.toInt()
    private const val GREY = 0xFF888888.toInt()
    private const val TICK = 0xBFFFFFFF.toInt()
    private val REC_RED = LevelPalette.color(AlarmLevel.DANGER, LevelPalette.Variant.ON_BLACK)
}
