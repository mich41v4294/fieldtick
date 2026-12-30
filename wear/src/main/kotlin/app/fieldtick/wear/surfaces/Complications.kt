package app.fieldtick.wear.surfaces

import android.app.PendingIntent
import android.content.Context
import android.graphics.drawable.Icon
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.annotation.StringRes
import androidx.wear.watchface.complications.data.ColorRamp
import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationText
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.CountUpTimeReference
import androidx.wear.watchface.complications.data.GoalProgressComplicationData
import androidx.wear.watchface.complications.data.MonochromaticImageComplicationData
import androidx.wear.watchface.complications.data.SmallImage
import androidx.wear.watchface.complications.data.SmallImageComplicationData
import androidx.wear.watchface.complications.data.SmallImageType
import androidx.wear.watchface.complications.data.LongTextComplicationData
import androidx.wear.watchface.complications.data.MonochromaticImage
import androidx.wear.watchface.complications.data.PlainComplicationText
import androidx.wear.watchface.complications.data.RangedValueComplicationData
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import androidx.wear.watchface.complications.data.TimeDifferenceComplicationText
import androidx.wear.watchface.complications.data.TimeDifferenceStyle
import androidx.wear.watchface.complications.datasource.ComplicationDataTimeline
import androidx.wear.watchface.complications.datasource.TimeInterval
import androidx.wear.watchface.complications.datasource.TimelineEntry
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.LinkState
import app.fieldtick.wear.R
import app.fieldtick.wear.WatchNotifications
import app.fieldtick.wear.logic.Fmt
import app.fieldtick.wear.logic.Quantity
import app.fieldtick.wear.logic.SurfaceFormat
import app.fieldtick.wear.logic.SurfaceModel
import app.fieldtick.wear.logic.SurfaceRules
import app.fieldtick.wear.logic.SurfaceStatus
import java.time.Duration
import java.time.Instant
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.ceil
import kotlin.math.log10
import kotlin.math.pow

/** Which of our complications. */
enum class ComplicationKind { DOSE_RATE, CUMULATIVE_DOSE, STATUS }

/**
 * Builds the complication data for both data sources. Every non-live state says so ("–", "offline", an age
 * that the watch face keeps counting); a live value comes with a timeline override that turns it into the
 * stale variant by itself if no newer push arrives (watch faces that support timelines).
 */
class ComplicationFactory(
    private val context: Context,
    private val tapAction: PendingIntent? = WatchNotifications.openAppIntent(context),
    private val locale: Locale = Locale.getDefault(),
) {
    private val icon: MonochromaticImage by lazy {
        MonochromaticImage.Builder(Icon.createWithResource(context, R.drawable.ic_stat_radiation)).build()
    }

    private val iconWarning: MonochromaticImage by lazy {
        MonochromaticImage.Builder(Icon.createWithResource(context, R.drawable.ic_warning)).build()
    }

    /**
     * The accumulated dose gets its own icon (ascending bars, like the app's charts) so the two dose
     * complications never look alike: current radiation is the radiation trefoil, accumulated dose the
     * bars that pile up.
     */
    private val iconDose: MonochromaticImage by lazy {
        MonochromaticImage.Builder(Icon.createWithResource(context, R.drawable.ic_stat_dose_total)).build()
    }

    /**
     * Supported types per kind, also declared in the manifest (SUPPORTED_TYPES). Every kind offers the text types
     * (SHORT_TEXT <= 5 characters, LONG_TEXT), the gauge (RANGED_VALUE) and the icon forms (MONOCHROMATIC_IMAGE,
     * SMALL_IMAGE as a tintable icon) that stock watch faces, Samsung's included, use; the cumulative dose also
     * offers GOAL_PROGRESS (the session dose against its alarm level).
     */
    fun supports(kind: ComplicationKind, type: ComplicationType): Boolean = when {
        // GOAL_PROGRESS exists from Wear OS 4 (API 33); on older watches the platform has no such type.
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && type == ComplicationType.GOAL_PROGRESS -> kind == ComplicationKind.CUMULATIVE_DOSE
        type == ComplicationType.SHORT_TEXT || type == ComplicationType.LONG_TEXT || type == ComplicationType.RANGED_VALUE ||
            type == ComplicationType.MONOCHROMATIC_IMAGE || type == ComplicationType.SMALL_IMAGE -> true
        else -> false
    }

    /** The icon-only forms: [icon] tinted by the face (a Samsung/Wear face draws it in its own colour). */
    private fun iconOnly(type: ComplicationType, icon: MonochromaticImage, cd: ComplicationText): ComplicationData? = when (type) {
        ComplicationType.MONOCHROMATIC_IMAGE -> MonochromaticImageComplicationData.Builder(icon, cd).setTapAction(tapAction).build()
        ComplicationType.SMALL_IMAGE -> SmallImageComplicationData.Builder(SmallImage.Builder(icon.image, SmallImageType.ICON).build(), cd)
            .setTapAction(tapAction).build()
        else -> null
    }

    /**
     * @param graceMs how long past the model's stale point the live variant may still show (the gap until the
     *   next push is due).
     */
    fun timeline(kind: ComplicationKind, type: ComplicationType, m: SurfaceModel, graceMs: Long): ComplicationDataTimeline? {
        val now = data(kind, type, m) ?: return null
        val staleAt = m.staleAtWallMs ?: return ComplicationDataTimeline(now, emptyList())
        val start = Instant.ofEpochMilli(staleAt + graceMs)
        val stale = data(kind, type, m.asStale()) ?: return ComplicationDataTimeline(now, emptyList())
        // Overrides win while valid; a year is "until the next push".
        return ComplicationDataTimeline(now, listOf(TimelineEntry(TimeInterval(start, start.plus(Duration.ofDays(365))), stale)))
    }

    fun data(kind: ComplicationKind, type: ComplicationType, m: SurfaceModel): ComplicationData? = when (kind) {
        ComplicationKind.DOSE_RATE -> rate(type, m)
        ComplicationKind.CUMULATIVE_DOSE -> dose(type, m)
        ComplicationKind.STATUS -> status(type, m)
    }

    // ---- Dose rate -----------------------------------------------------------------------------------------

    private fun rate(type: ComplicationType, m: SurfaceModel): ComplicationData? {
        val hero = SurfaceFormat.hero(m, locale)
        val cd = if (m.showsRate) text(context.getString(R.string.cd_surf_rate, hero.toString()) + levelSuffix(m.level))
        else text(R.string.cd_surf_no_data)
        return when (type) {
            ComplicationType.SHORT_TEXT -> ShortTextComplicationData.Builder(
                text(if (m.showsRate) hero.value else DASH), cd,
            ).setTitle(if (m.showsRate) text(hero.unit) else shortStateTitle(m))
                .setMonochromaticImage(icon).setTapAction(tapAction).build()

            ComplicationType.LONG_TEXT -> LongTextComplicationData.Builder(
                if (m.showsRate) text("$hero · " + levelName(m.level)) else longStateText(m), cd,
            ).setTitle(if (m.showsRate) text(rateTitle(m)) else text(R.string.app_name))
                .setMonochromaticImage(icon).setTapAction(tapAction).build()

            ComplicationType.RANGED_VALUE -> RangedValueComplicationData.Builder(
                value = if (m.showsRate) SurfaceRules.gaugeFraction(m.doseRate) else 0f, min = 0f, max = 1f, contentDescription = cd,
            ).setText(text(if (m.showsRate) hero.value else DASH))
                .setTitle(if (m.showsRate) text(hero.unit) else shortStateTitle(m))
                .setMonochromaticImage(icon)
                .setColorRamp(ColorRamp(RAMP, true))
                .setTapAction(tapAction).build()

            else -> iconOnly(type, icon, cd)
        }
    }

    /** "WARNING" while an alarm is up, else "×2.4 background" (or the app name before a background exists). */
    private fun rateTitle(m: SurfaceModel): String = when {
        m.level != AlarmLevel.NONE -> levelName(m.level)
        m.ratio.isFinite() -> context.getString(R.string.surf_ratio_background, Fmt.ratio(m.ratio, locale))
        else -> context.getString(R.string.complication_dose_rate)
    }

    // ---- Cumulative dose -----------------------------------------------------------------------------------

    private fun dose(type: ComplicationType, m: SurfaceModel): ComplicationData? {
        val session = SurfaceFormat.dose(m.sessionDose, locale)
        val has = m.hasSessionDose
        val cd = if (has) text(context.getString(R.string.cd_surf_dose, session.toString())) else text(R.string.cd_surf_no_data)
        // Old dose values stay visible (they are history) but always carry their age.
        // The age takes the title slot, so the unit rides along ("8h μSv"): an old value never shows without its unit.
        val ageTitle = if (has && !m.sessionDoseCurrent) ageWithUnit(session.unit, m) else null
        return when (type) {
            ComplicationType.SHORT_TEXT -> ShortTextComplicationData.Builder(text(if (has) session.value else DASH), cd)
                .setTitle(ageTitle ?: text(if (has) session.unit else context.getString(R.string.surf_short_dose)))
                .setMonochromaticImage(iconDose).setTapAction(tapAction).build()

            ComplicationType.LONG_TEXT -> {
                val device = m.deviceDose.takeIf { it.isFinite() && it >= 0f }?.let { SurfaceFormat.dose(it, locale).toString() }
                val body = when {
                    has && device != null -> context.getString(R.string.surf_dose_long, session.toString(), device)
                    has -> context.getString(R.string.surf_dose_long_session, session.toString())
                    device != null -> context.getString(R.string.surf_dose_long_detector, device)
                    else -> context.getString(R.string.surf_no_session)
                }
                val title = when {
                    has && !m.sessionDoseCurrent -> age(R.string.surf_ago, m)
                    m.sessionDoseAlarm.isFinite() && m.sessionDoseAlarm > 0f ->
                        text(context.getString(R.string.surf_dose_alarm_at, SurfaceFormat.dose(m.sessionDoseAlarm, locale).toString()))
                    else -> text(R.string.complication_cumulative_dose)
                }
                LongTextComplicationData.Builder(text(body), cd).setTitle(title)
                    .setMonochromaticImage(iconDose).setTapAction(tapAction).build()
            }

            ComplicationType.RANGED_VALUE -> {
                val v = if (has) m.sessionDose else 0f
                val threshold = m.sessionDoseAlarm.takeIf { it.isFinite() && it > 0f }
                // Against the session-dose alarm if the phone has one; otherwise against the next decade.
                val max = threshold ?: decadeCeiling(v)
                RangedValueComplicationData.Builder(value = v.coerceIn(0f, max), min = 0f, max = max, contentDescription = cd)
                    .setText(text(if (has) session.value else DASH))
                    .setTitle(ageTitle ?: text(session.unit))
                    .setMonochromaticImage(iconDose)
                    .apply { if (threshold != null) setColorRamp(ColorRamp(RAMP_DOSE, true)) }
                    .setTapAction(tapAction).build()
            }

            else -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && type == ComplicationType.GOAL_PROGRESS) {
                goalProgress(m, has, cd, session, ageTitle)
            } else {
                iconOnly(type, iconDose, cd)
            }
        }
    }

    /** Session dose against the phone's session-dose alarm (else the next decade): a progress ring on faces that draw one. */
    @RequiresApi(33)
    private fun goalProgress(
        m: SurfaceModel,
        has: Boolean,
        cd: ComplicationText,
        session: Quantity,
        ageTitle: ComplicationText?,
    ): ComplicationData {
        val v = if (has) m.sessionDose else 0f
        val target = m.sessionDoseAlarm.takeIf { it.isFinite() && it > 0f } ?: decadeCeiling(v)
        return GoalProgressComplicationData.Builder(value = v.coerceAtLeast(0f), targetValue = target, contentDescription = cd)
            .setText(text(if (has) session.value else DASH))
            .setTitle(ageTitle ?: text(session.unit))
            .setMonochromaticImage(iconDose)
            .setColorRamp(ColorRamp(RAMP_DOSE, true))
            .setTapAction(tapAction).build()
    }

    // ---- Status ------------------------------------------------------------------------------------------

    /**
     * The health of the whole setup at a glance: the alarm level wins, then "offline"/age, then the
     * prospecting details (recording, detector battery, background ratio, link).
     */
    private fun status(type: ComplicationType, m: SurfaceModel): ComplicationData? {
        val cd = text(R.string.cd_surf_status)
        return when (type) {
            ComplicationType.SHORT_TEXT -> {
                val short: Pair<ComplicationText, ComplicationText?> = when {
                    // "Connection lost" does not fit a short text (Samsung faces clip at ~7 characters): "offline".
                    m.level == AlarmLevel.CONNECTION_LOST -> text(R.string.surf_short_offline) to null
                    m.level != AlarmLevel.NONE -> text(levelName(m.level)) to null
                    m.status == SurfaceStatus.DETECTOR_OFFLINE -> text(R.string.surf_short_offline) to text(R.string.status_title)
                    m.status == SurfaceStatus.STALE || m.status == SurfaceStatus.ENDED ->
                        age(R.string.surf_age_short, m) to text(R.string.status_title)
                    m.showsRate && m.recording -> text(R.string.rec) to text(R.string.status_title)
                    m.showsRate && m.batteryPct >= 0 ->
                        text(context.getString(R.string.surf_short_battery, m.batteryPct)) to text(R.string.status_title)
                    else -> text(DASH) to text(R.string.status_title)
                }
                ShortTextComplicationData.Builder(short.first, cd)
                    .apply { short.second?.let { setTitle(it) } }
                    .setMonochromaticImage(icon).setTapAction(tapAction).build()
            }

            ComplicationType.LONG_TEXT -> {
                val title = when {
                    m.level != AlarmLevel.NONE -> text(levelName(m.level))
                    m.status == SurfaceStatus.STALE || m.status == SurfaceStatus.ENDED -> age(R.string.surf_ago, m)
                    else -> text(R.string.status_title)
                }
                val body = statusDetails(m)
                LongTextComplicationData.Builder(text(body), cd).setTitle(title)
                    .setMonochromaticImage(icon).setTapAction(tapAction).build()
            }

            // The alarm level as a 0..5 code (see [levelCode]): the Watch Face Format watch faces cannot run code,
            // so they colour the status chip and the bezel band from this value.
            ComplicationType.RANGED_VALUE -> {
                val short = status(ComplicationType.SHORT_TEXT, m) as ShortTextComplicationData
                RangedValueComplicationData.Builder(value = levelCode(m).toFloat(), min = 0f, max = LEVEL_CODE_MAX.toFloat(), contentDescription = cd)
                    .setText(short.text)
                    .setTitle(short.title)
                    .setMonochromaticImage(icon)
                    .setColorRamp(ColorRamp(intArrayOf(levelColour(m)), false))
                    .setTapAction(tapAction).build()
            }

            // Icon by level: the warning triangle while any alarm is up, else the radiation trefoil.
            else -> iconOnly(
                type, if (m.level != AlarmLevel.NONE) iconWarning else icon,
                if (m.level != AlarmLevel.NONE) text(context.getString(R.string.cd_level, levelName(m.level))) else cd,
            )
        }
    }

    /**
     * Alarm level as the status gauge value: 0 normal, 1 notice, 2 warning, 3 danger, 4 connection lost,
     * 5 no data / stale / offline / ended (no live reading, neutral grey on the watch faces).
     */
    private fun levelCode(m: SurfaceModel): Int = when {
        m.level != AlarmLevel.NONE -> m.level.ordinal
        m.status == SurfaceStatus.LIVE || m.status == SurfaceStatus.LAGGING -> 0
        else -> LEVEL_CODE_NO_DATA
    }

    private fun levelColour(m: SurfaceModel): Int =
        if (levelCode(m) == LEVEL_CODE_NO_DATA) NO_DATA_ARGB else WatchNotifications.levelArgb(m.level)

    /** "Detector offline · ×1.4 background · 1.2σ · Battery 82% · REC" — whatever applies, in that order. */
    private fun statusDetails(m: SurfaceModel): String {
        val parts = mutableListOf<String>()
        when (m.status) {
            // An ended or never-started session has no living details worth showing.
            SurfaceStatus.ENDED -> return context.getString(R.string.surf_session_ended)
            SurfaceStatus.NO_DATA -> return context.getString(R.string.surf_no_session)
            SurfaceStatus.DETECTOR_OFFLINE -> parts += context.getString(R.string.surf_detector_offline)
            else -> {}
        }
        if (m.showsRate && m.ratio.isFinite()) parts += context.getString(R.string.surf_ratio_background, Fmt.ratio(m.ratio, locale))
        if (m.showsRate && m.sigma.isFinite()) parts += Fmt.sigma(m.sigma, locale)
        if (m.batteryPct >= 0) parts += context.getString(R.string.status_battery, m.batteryPct)
        if (m.recording) parts += context.getString(R.string.rec)
        if (m.muted) parts += context.getString(R.string.surf_muted)
        if (m.phoneReachable == false) parts += context.getString(R.string.status_phone_unreachable)
        m.link?.takeIf { it != LinkState.CONNECTED }?.let { parts += context.getString(linkString(it)) }
        if (parts.isEmpty()) parts += context.getString(R.string.tile_live)
        return parts.joinToString(" · ")
    }

    private fun linkString(link: LinkState): Int = when (link) {
        LinkState.SCANNING -> R.string.link_scanning
        LinkState.CONNECTING -> R.string.link_connecting
        LinkState.CONNECTED -> R.string.link_connected
        LinkState.RECONNECTING -> R.string.link_reconnecting
        LinkState.NO_DATA -> R.string.link_no_data
        LinkState.DISCONNECTED -> R.string.link_disconnected
    }

    // ---- State texts ---------------------------------------------------------------------------------------

    /** Short title for a non-live rate: the age when stale/ended, "offline", or nothing yet. */
    private fun shortStateTitle(m: SurfaceModel): ComplicationText = when (m.status) {
        SurfaceStatus.STALE, SurfaceStatus.ENDED -> age(R.string.surf_age_short, m)
        SurfaceStatus.DETECTOR_OFFLINE -> text(R.string.surf_short_offline)
        else -> text(SurfaceFormat.UNIT_RATE.takeUnless { m.heroCps } ?: SurfaceFormat.UNIT_CPS)
    }

    private fun longStateText(m: SurfaceModel): ComplicationText = when (m.status) {
        SurfaceStatus.STALE -> age(R.string.surf_no_data_for, m)
        SurfaceStatus.DETECTOR_OFFLINE -> text(R.string.surf_detector_offline)
        SurfaceStatus.ENDED -> text(R.string.surf_session_ended)
        else -> text(R.string.surf_no_session)
    }

    /** A text the watch face keeps current: "^1" becomes the time since the frame arrived ("4m"). */
    private fun age(@StringRes template: Int, m: SurfaceModel): ComplicationText = age(context.getString(template), m)

    /** The age with the value's unit behind it, e.g. "8h μSv" (short enough for a title slot). */
    private fun ageWithUnit(unit: String, m: SurfaceModel): ComplicationText {
        if (m.receivedWallMs == null) return text(unit)
        return age(context.getString(R.string.surf_age_short) + " " + unit, m)
    }

    private fun age(template: String, m: SurfaceModel): ComplicationText {
        val since = m.receivedWallMs ?: return text(DASH)
        return TimeDifferenceComplicationText.Builder(TimeDifferenceStyle.SHORT_SINGLE_UNIT, CountUpTimeReference(Instant.ofEpochMilli(since)))
            .setMinimumTimeUnit(TimeUnit.MINUTES)
            .setText(template)
            .build()
    }

    private fun levelSuffix(level: AlarmLevel) = if (level == AlarmLevel.NONE) "" else ", " + levelName(level)

    private fun levelName(level: AlarmLevel): String = context.getString(
        when (level) {
            AlarmLevel.NONE -> R.string.level_none
            AlarmLevel.NOTICE -> R.string.level_notice
            AlarmLevel.WARNING -> R.string.level_warning
            AlarmLevel.DANGER -> R.string.level_danger
            AlarmLevel.CONNECTION_LOST -> R.string.level_connection_lost
        },
    )

    private fun text(s: String): ComplicationText = PlainComplicationText.Builder(s).build()
    private fun text(@StringRes id: Int): ComplicationText = text(context.getString(id))

    /** Sample data for the complication picker. */
    fun preview(kind: ComplicationKind, type: ComplicationType): ComplicationData? = data(kind, type, PREVIEW_MODEL)

    companion object {
        const val DASH = app.fieldtick.model.UnitFormat.DASH

        /** The status gauge: value 0..[LEVEL_CODE_MAX], [LEVEL_CODE_NO_DATA] = nothing live to show. */
        const val LEVEL_CODE_NO_DATA = 5
        const val LEVEL_CODE_MAX = 5
        private const val NO_DATA_ARGB = 0xFF8B9298.toInt()

        /** Green → amber → orange → red along the log gauge (a hint; the watch face may ignore it). */
        private val RAMP = intArrayOf(
            WatchNotifications.levelArgb(AlarmLevel.NONE),
            WatchNotifications.levelArgb(AlarmLevel.NOTICE),
            WatchNotifications.levelArgb(AlarmLevel.WARNING),
            WatchNotifications.levelArgb(AlarmLevel.DANGER),
        )
        private val RAMP_DOSE = intArrayOf(
            WatchNotifications.levelArgb(AlarmLevel.NONE),
            WatchNotifications.levelArgb(AlarmLevel.NOTICE),
            WatchNotifications.levelArgb(AlarmLevel.WARNING),
        )

        val PREVIEW_MODEL = SurfaceModel(
            status = SurfaceStatus.LIVE, level = AlarmLevel.NONE, heroCps = false,
            doseRate = 0.124f, cps = 21.3f, cpsErrPct = 8f, ratio = 1.4f,
            sessionDose = 0.42f, sessionDoseAlarm = 10f, deviceDose = 118f,
        )

        /** 1, 10, 100 … µSv: the smallest power of ten ≥ [v] (at least 1). */
        fun decadeCeiling(v: Float): Float {
            if (!v.isFinite() || v <= 1f) return 1f
            return 10.0.pow(ceil(log10(v.toDouble()))).toFloat().coerceAtLeast(v)
        }
    }
}
