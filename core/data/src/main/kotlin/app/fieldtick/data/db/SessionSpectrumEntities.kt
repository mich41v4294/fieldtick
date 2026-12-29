package app.fieldtick.data.db

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query

/*
 * The spectrum along the walk (schema v21): one row per ~20 s slice of a recording, linked to the session by its
 * times only (a spectrum carries no location). Kept apart from `spectra`, which stays the user-facing list of
 * deliberately saved spectra. See docs/design/SPECTRUM_ANALYSIS.md ("Spectrum along the walk").
 */

/**
 * The counts the detector gathered between [startWallMs] and [endWallMs] of one session: the **difference** of two
 * reads of its spectrum (so the rows of a session add up to its accumulated spectrum), not a cumulative spectrum.
 * [counts] is persisted as a compressed BLOB ([SpectrumCodec]); a slice with few counts is a few dozen bytes.
 * The calibration `E(keV) = a0 + a1·x + a2·x² + a3·x³` (N42 lower-edge convention, like [SpectrumSnapshot]) is the one
 * in effect for that slice, so a calibration change mid-walk is kept per row.
 */
@Entity(
    tableName = "session_spectra",
    foreignKeys = [ForeignKey(Session::class, ["id"], ["sessionId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["sessionId", "startWallMs"])],
)
class SessionSpectrumRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: Long,
    val startWallMs: Long,
    val endWallMs: Long,
    /** Detector accumulation time of the slice, s (the difference of the two reads' durations). */
    val liveTimeS: Double,
    val a0: Double,
    val a1: Double,
    val a2: Double,
    @ColumnInfo(defaultValue = "0")
    val a3: Double = 0.0,
    /** Number of channels, denormalised (the BLOB is not decoded to answer "how many"). */
    val channels: Int,
    /** Sum of [counts], denormalised for lists and the "enough counts" checks. */
    val totalCounts: Long,
    /** Bit 0 ([FLAG_AFTER_RESET]): the detector's spectrum restarted before this slice, so it is not continuous with the previous row. */
    @ColumnInfo(defaultValue = "0")
    val flags: Int = 0,
    /** [app.fieldtick.model.CalibrationSourceKind.code] of the calibration used; null when unknown (imports). */
    val calSource: String? = null,
    val counts: LongArray,
) {
    val coefficients: List<Double> get() = if (a3 != 0.0) listOf(a0, a1, a2, a3) else listOf(a0, a1, a2)

    fun copy(
        id: Long = this.id, sessionId: Long = this.sessionId, startWallMs: Long = this.startWallMs, endWallMs: Long = this.endWallMs,
        liveTimeS: Double = this.liveTimeS, a0: Double = this.a0, a1: Double = this.a1, a2: Double = this.a2, a3: Double = this.a3,
        flags: Int = this.flags, calSource: String? = this.calSource, counts: LongArray = this.counts,
    ) = SessionSpectrumRow(id, sessionId, startWallMs, endWallMs, liveTimeS, a0, a1, a2, a3, counts.size, counts.sum(), flags, calSource, counts)

    override fun equals(other: Any?): Boolean = other is SessionSpectrumRow && id == other.id && sessionId == other.sessionId &&
        startWallMs == other.startWallMs && endWallMs == other.endWallMs && liveTimeS == other.liveTimeS &&
        a0 == other.a0 && a1 == other.a1 && a2 == other.a2 && a3 == other.a3 && flags == other.flags &&
        calSource == other.calSource && counts.contentEquals(other.counts)

    override fun hashCode(): Int = (id.hashCode() * 31 + sessionId.hashCode()) * 31 + startWallMs.hashCode()

    companion object {
        const val FLAG_AFTER_RESET = 1
        /** The most rows one session keeps (about 33 h at the default 20 s); older recordings stop adding, never drop rows. */
        const val MAX_ROWS_PER_SESSION = 6_000
    }
}

/** A row without its BLOB: enough to list, to draw time axes and to find the slices of a range. */
data class SessionSpectrumInfo(
    val id: Long,
    val startWallMs: Long,
    val endWallMs: Long,
    val liveTimeS: Double,
    val channels: Int,
    val totalCounts: Long,
    val flags: Int,
)

/** A session's id and times (end null while it records), to match an imported spectrogram to the walk it belongs to. */
data class SessionTimesRow(val id: Long, val startWallMs: Long, val endWallMs: Long?)

@Dao
interface SessionSpectrumDao {
    @Insert suspend fun insert(row: SessionSpectrumRow): Long

    @Insert suspend fun insertAll(rows: List<SessionSpectrumRow>): List<Long>

    @Query("SELECT * FROM session_spectra WHERE sessionId = :sessionId ORDER BY startWallMs, id")
    suspend fun forSession(sessionId: Long): List<SessionSpectrumRow>

    /** The slices overlapping `[fromMs, toMs]`. */
    @Query("SELECT * FROM session_spectra WHERE sessionId = :sessionId AND endWallMs >= :fromMs AND startWallMs <= :toMs ORDER BY startWallMs, id")
    suspend fun inRange(sessionId: Long, fromMs: Long, toMs: Long): List<SessionSpectrumRow>

    @Query(
        """SELECT id, startWallMs, endWallMs, liveTimeS, channels, totalCounts, flags
           FROM session_spectra WHERE sessionId = :sessionId ORDER BY startWallMs, id""",
    )
    suspend fun infoForSession(sessionId: Long): List<SessionSpectrumInfo>

    @Query("SELECT COUNT(*) FROM session_spectra WHERE sessionId = :sessionId")
    suspend fun count(sessionId: Long): Int

    /** Sessions (of [ids]) that have at least one slice. */
    @Query("SELECT DISTINCT sessionId FROM session_spectra WHERE sessionId IN (:ids)")
    suspend fun sessionsWithSpectra(ids: List<Long>): List<Long>

    @Query("SELECT MAX(endWallMs) FROM session_spectra WHERE sessionId = :sessionId")
    suspend fun lastEnd(sessionId: Long): Long?

    @Query("SELECT id, startWallMs, endWallMs FROM sessions WHERE startWallMs <= :toMs AND COALESCE(endWallMs, :toMs) >= :fromMs ORDER BY startWallMs")
    suspend fun sessionsOverlapping(fromMs: Long, toMs: Long): List<SessionTimesRow>

    @Query("SELECT COUNT(*) FROM session_spectra WHERE sessionId = :sessionId AND endWallMs >= :fromMs AND startWallMs <= :toMs")
    suspend fun countInRange(sessionId: Long, fromMs: Long, toMs: Long): Int

    @Query("DELETE FROM session_spectra WHERE sessionId = :sessionId")
    suspend fun deleteForSession(sessionId: Long): Int
}
