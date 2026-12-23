package app.fieldtick.detector

/**
 * App features that depend on the connected detector, described by what they need from its
 * [Capabilities]. Settings screens show each one as available, partly available, unsupported or
 * unknown (no detector yet) — computed here from capabilities only, never from a vendor list.
 */
enum class FeaturePart {
    /** The detector stores dose-rate alarm levels of its own ([DeviceAlarmSpec.doseRateMicroSvH]). */
    DOSE_RATE_LEVELS,
    DOSE_LEVELS,
    COUNT_RATE_LEVELS,
    /** Per-event sources: clicks off while alarms still beep ([Capability.ALERT_SOURCES] incl. [AlertSource.CLICKS]). */
    CLICKS_OFF,
    /** The detector's sound can be switched on ([Capability.SOUND_CONTROL]). */
    ALARM_SOUND,
    ALARM_VIBRATION,
    BATTERY_LEVEL,
    SPECTRUM,
}

/**
 * A detector-dependent feature: it is unsupported without all of [essential], partly supported when
 * some of [optional] are missing.
 */
enum class DetectorFeature(val essential: List<FeaturePart>, val optional: List<FeaturePart> = emptyList()) {
    /** "Write alarms to the detector": see [BackupAlarms.plan] for exactly what is written. */
    BACKUP_ALARMS(listOf(FeaturePart.DOSE_RATE_LEVELS), listOf(FeaturePart.CLICKS_OFF, FeaturePart.ALARM_SOUND, FeaturePart.ALARM_VIBRATION)),

    /** The detector-battery alarm. */
    DETECTOR_BATTERY_ALARM(listOf(FeaturePart.BATTERY_LEVEL)),

    /** Spectrum views, spectrum steps of the rock measurement, isotope hints. */
    SPECTRUM(listOf(FeaturePart.SPECTRUM)),
}

enum class Availability {
    AVAILABLE,
    /** Works, but some optional parts are missing ([FeatureSupport.missing]). */
    PARTIAL,
    UNSUPPORTED,
    /** No detector connected and none remembered. */
    UNKNOWN,
}

data class FeatureSupport(
    val feature: DetectorFeature,
    val availability: Availability,
    /** Parts this detector supports (empty when [Availability.UNKNOWN]). */
    val supported: List<FeaturePart> = emptyList(),
    /** Parts it lacks (essential and optional). */
    val missing: List<FeaturePart> = emptyList(),
)

object DetectorFeatures {
    /** Whether [caps] provide [part]. */
    fun supports(part: FeaturePart, caps: Capabilities): Boolean {
        val levels = Capability.DEVICE_ALARM_LEVELS in caps
        val spec = caps.deviceAlarms
        return when (part) {
            // A driver without a DeviceAlarmSpec but with levels (older drivers) has dose-rate levels only.
            FeaturePart.DOSE_RATE_LEVELS -> levels && (spec?.doseRateMicroSvH != null || (spec == null && caps.deviceAlarmLevels > 0))
            FeaturePart.DOSE_LEVELS -> levels && spec?.doseMicroSv != null
            FeaturePart.COUNT_RATE_LEVELS -> levels && spec?.countRateCps != null
            FeaturePart.CLICKS_OFF -> Capability.ALERT_SOURCES in caps && AlertSource.CLICKS in caps.alertSources
            FeaturePart.ALARM_SOUND -> Capability.SOUND_CONTROL in caps
            FeaturePart.ALARM_VIBRATION -> Capability.VIBRATION_CONTROL in caps
            FeaturePart.BATTERY_LEVEL -> Capability.BATTERY in caps
            FeaturePart.SPECTRUM -> Capability.SPECTRUM in caps
        }
    }

    /** Availability of [feature] on a detector with [caps]; null caps = [Availability.UNKNOWN]. */
    fun support(feature: DetectorFeature, caps: Capabilities?): FeatureSupport {
        if (caps == null) return FeatureSupport(feature, Availability.UNKNOWN)
        val all = feature.essential + feature.optional
        val (have, lack) = all.partition { supports(it, caps) }
        val availability = when {
            feature.essential.any { it in lack } -> Availability.UNSUPPORTED
            lack.isNotEmpty() -> Availability.PARTIAL
            else -> Availability.AVAILABLE
        }
        return FeatureSupport(feature, availability, have, lack)
    }
}

/** The detector's own backup alarm configuration FieldTick writes on connect ("Write alarms to the detector"). */
object BackupAlarms {
    /** Alarm sources without clicks and button beeps. */
    val ALARMS_ONLY: Set<AlertSource> = AlertSource.entries.filterTo(LinkedHashSet()) { it != AlertSource.BUTTONS && it != AlertSource.CLICKS }

    /**
     * Exactly what is written to a detector with [caps] (null fields are left alone): the app's NOTICE and WARNING
     * dose-rate thresholds as its levels (as many as it has, clamped into its range), clicks and button beeps off but
     * every alarm source on — only with [FeaturePart.CLICKS_OFF] — and sound / vibration on where switchable.
     * Null when the detector has no dose-rate levels ([DetectorFeature.BACKUP_ALARMS] unsupported).
     */
    fun plan(noticeMicroSvH: Double, warningMicroSvH: Double, caps: Capabilities): DeviceAlarmSettings? {
        if (!DetectorFeatures.supports(FeaturePart.DOSE_RATE_LEVELS, caps)) return null
        val count = (caps.deviceAlarms?.levels ?: caps.deviceAlarmLevels).coerceIn(1, 2)
        val range = caps.deviceAlarms?.doseRateMicroSvH
        val levels = listOf(noticeMicroSvH, warningMicroSvH).take(count).map { v -> range?.let { v.coerceIn(it.min, it.max) } ?: v }
        val masks = DetectorFeatures.supports(FeaturePart.CLICKS_OFF, caps)
        return DeviceAlarmSettings(
            doseRateLevelsMicroSvH = levels,
            soundSources = if (masks) ALARMS_ONLY.intersect(caps.alertSources) else null,
            // Clicks can't vibrate anyway.
            vibrationSources = if (masks) (ALARMS_ONLY - AlertSource.CLICKS).intersect(caps.alertSources) else null,
            soundOn = if (Capability.SOUND_CONTROL in caps) true else null,
            vibrationOn = if (Capability.VIBRATION_CONTROL in caps) true else null,
        )
    }
}
