package app.fieldtick.wear.surfaces

import android.app.PendingIntent
import android.content.Context
import android.graphics.drawable.Icon
import androidx.annotation.StringRes
import androidx.wear.watchface.complications.data.ColorRamp
import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationText
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.CountUpTimeReference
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

    /** Supported types per kind, also declared in the manifest. */
    fun supports(kind: ComplicationKind, type: ComplicationType): Boolean = when (kind) {
        ComplicationKind.STATUS -> type == ComplicationType.SHORT_TEXT || type == ComplicationType.LONG_TEXT
        else -> type == ComplicationType.SHORT_TEXT || type == ComplicationType.LONG_TEXT || type == ComplicationType.RANGED_VALUE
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
                if (m.showsRate) text(SurfaceFormat.rateLine(m, locale)) else longStateText(m), cd,
            ).setTitle(if (m.showsRate) text(rateTitle(m)) else text(R.string.app_name))
                .setMonochromaticImage(icon).setTapAction(tapAction).build()

            ComplicationType.RANGED_VALUE -> RangedValueComplicationData.Builder(
                value = if (m.showsRate) SurfaceRules.gaugeFraction(m.doseRate) else 0f, min = 0f, max = 1f, contentDescription = cd,
            ).setText(text(if (m.showsRate) hero.value else DASH))
                .setTitle(if (m.showsRate) text(hero.unit) else shortStateTitle(m))
                .setMonochromaticImage(icon)
                .setColorRamp(ColorRamp(RAMP, true))
                .setTapAction(tapAction).build()

            else -> null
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
        val ageTitle = if (has && !m.sessionDoseCurrent) age(R.string.surf_age_short, m) else null
        return when (type) {
            ComplicationType.SHORT_TEXT -> ShortTextComplicationData.Builder(text(if (has) session.value else DASH), cd)
                .setTitle(ageTitle ?: text(if (has) session.unit else context.getString(R.string.surf_short_dose)))
                .setMonochromaticImage(icon).setTapAction(tapAction).build()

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
                    .setMonochromaticImage(icon).setTapAction(tapAction).build()
            }

            ComplicationType.RANGED_VALUE -> {
                val v = if (has) m.sessionDose else 0f
                val threshold = m.sessionDoseAlarm.takeIf { it.isFinite() && it > 0f }
                // Against the session-dose alarm if the phone has one; otherwise against the next decade.
                val max = threshold ?: decadeCeiling(v)
                RangedValueComplicationData.Builder(value = v.coerceIn(0f, max), min = 0f, max = max, contentDescription = cd)
                    .setText(text(if (has) session.value else DASH))
                    .setTitle(ageTitle ?: text(session.unit))
                    .setMonochromaticImage(icon)
                    .apply { if (threshold != null) setColorRamp(ColorRamp(RAMP_DOSE, true)) }
                    .setTapAction(tapAction).build()
            }

            else -> null
        }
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

            else -> null
        }
    }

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
    private fun age(@StringRes template: Int, m: SurfaceModel): ComplicationText {
        val since = m.receivedWallMs ?: return text(DASH)
        return TimeDifferenceComplicationText.Builder(TimeDifferenceStyle.SHORT_SINGLE_UNIT, CountUpTimeReference(Instant.ofEpochMilli(since)))
            .setMinimumTimeUnit(TimeUnit.MINUTES)
            .setText(context.getString(template))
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
        const val DASH = "–"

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
