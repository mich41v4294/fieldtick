package app.fieldtick.model

/**
 * The one definition of "which alarm level does this reading reach". The alarm engine, the map, find cards, the Live
 * screen, the session chart and community places all ask here, so the same reading has the same level everywhere.
 *
 * Rules (each of the eight former copies followed some of them):
 *  - a rung whose threshold is zero, negative, NaN or infinite is DISABLED and is skipped (a restored old backup can carry one);
 *  - a reading that is NaN or infinite reaches no rung ([AlarmLevel.NONE]);
 *  - the relative ladder counts only when [AlarmConfig.relativeEnabled] and a finite ratio is known;
 *  - a reading reaches a rung when `value >= threshold`; the level is the highest rung reached.
 */
object AlarmLadder {
    /** True when a rung with this [threshold] is in force: zero, negative, NaN and infinite rungs are disabled. */
    fun isActive(threshold: Double): Boolean = threshold > 0.0 && threshold.isFinite()

    /**
     * Highest level of [ladder] reached by [value]. One rung is a [Pair]: reached at [Pair.first] (threshold, in the unit
     * of the reading), it gives [Pair.second]. NONE for a non-finite [value] or when no rung is reached.
     */
    fun levelOn(value: Double, ladder: List<Pair<Double, AlarmLevel>>): AlarmLevel {
        if (!value.isFinite()) return AlarmLevel.NONE
        var level = AlarmLevel.NONE
        for ((threshold, l) in ladder) if (value >= threshold && l > level) level = l
        return level
    }
}

/** Absolute dose-rate rungs in force (µSv/h), ascending, disabled rungs skipped. */
fun AlarmConfig.ladder(): List<Pair<Double, AlarmLevel>> = listOf(
    doseRateNotice to AlarmLevel.NOTICE,
    doseRateWarning to AlarmLevel.WARNING,
    doseRateDanger to AlarmLevel.DANGER,
).filter { AlarmLadder.isActive(it.first) }

/** Relative (× background) rungs in force; empty when the relative alarm is off, disabled rungs skipped. */
fun AlarmConfig.relativeLadder(): List<Pair<Double, AlarmLevel>> =
    if (!relativeEnabled) {
        emptyList()
    } else {
        listOf(
            relativeInteresting to AlarmLevel.NOTICE,
            relativeHot to AlarmLevel.WARNING,
        ).filter { AlarmLadder.isActive(it.first) }
    }

/** Level of an absolute dose rate [microSvH] on [ladder]. */
fun AlarmConfig.doseLevel(microSvH: Double): AlarmLevel = AlarmLadder.levelOn(microSvH, ladder())

/** Level of a reading's [ratio] to the background on [relativeLadder]; NONE when unknown. */
fun AlarmConfig.ratioLevel(ratio: Double?): AlarmLevel =
    if (ratio == null) AlarmLevel.NONE else AlarmLadder.levelOn(ratio, relativeLadder())

/** The higher of [doseLevel] and [ratioLevel]: what a find, map point or session peak is shown as. */
fun AlarmConfig.levelWithBackground(microSvH: Double, ratio: Double?): AlarmLevel =
    maxOf(doseLevel(microSvH), ratioLevel(ratio))
