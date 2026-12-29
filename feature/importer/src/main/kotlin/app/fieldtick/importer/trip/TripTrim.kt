package app.fieldtick.importer.trip

import app.fieldtick.data.db.SamplePoint
import app.fieldtick.data.db.Session
import app.fieldtick.export.SessionTrim
import app.fieldtick.export.ShareTrim
import app.fieldtick.export.TrimSpec
import app.fieldtick.export.TrimStats
import app.fieldtick.export.TrimWindow

/**
 * [SessionTrim] over stored samples: the window every share of a recorded walk uses (trip files, session exports, the
 * Žhavá místa summary and the sheets' previews), and the statistics of what is left.
 */
object TripTrim {
    fun window(samples: List<SamplePoint>, spec: TrimSpec): TrimWindow =
        SessionTrim.window(samples, spec, { it.wallMs }, { it.lat }, { it.lon }, { it.accuracyM?.toDouble() })

    /** The window of walk [sessionId] under a share's trim choice (the slider's range, else the Settings rule). */
    fun window(samples: List<SamplePoint>, trim: ShareTrim, sessionId: Long): TrimWindow =
        SessionTrim.window(samples, trim, sessionId, { it.wallMs }, { it.lat }, { it.lon }, { it.accuracyM?.toDouble() })

    fun keep(samples: List<SamplePoint>, window: TrimWindow): List<SamplePoint> = SessionTrim.keep(samples, window) { it.wallMs }

    private fun stats(samples: List<SamplePoint>): TrimStats? =
        SessionTrim.stats(samples, { it.wallMs }, { it.lat }, { it.lon }, { it.accuracyM?.toDouble() }, { it.doseRateMicroSvH }, { it.cps })

    /**
     * Statistics of the [kept] samples of [session] (whose samples are [all]). Dose and distance are the session's stored
     * totals scaled by the kept share of the same recomputation ([SessionTrim.scaled]), so a trimmed copy never claims more
     * than the walk had; maximum, hottest spot and times are those of the kept readings. Null when nothing is kept.
     */
    fun keptStats(session: Session, all: List<SamplePoint>, kept: List<SamplePoint>): TrimStats? {
        val k = stats(kept) ?: return null
        val w = stats(all) ?: return k
        return k.copy(
            doseMicroSv = SessionTrim.scaled(session.sessionDoseMicroSv, k.doseMicroSv, w.doseMicroSv),
            distanceM = SessionTrim.scaled(session.distanceM, k.distanceM, w.distanceM),
        )
    }
}
