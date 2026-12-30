package app.fieldtick.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface SessionDao {
    /** Raw insert; prefer [insert], which guarantees a non-blank `deviceKey`. */
    @Insert suspend fun insertRow(session: Session): Long

    /** Raw update; prefer [update], which guarantees a non-blank `deviceKey`. */
    @Update suspend fun updateRow(session: Session)

    /** Inserts [session]; a blank [Session.deviceKey] is stored as its `deviceSerial` (see [withDeviceKey]). */
    suspend fun insert(session: Session): Long = insertRow(session.withDeviceKey())

    /** Updates [session]; a blank [Session.deviceKey] is stored as its `deviceSerial`. */
    suspend fun update(session: Session) = updateRow(session.withDeviceKey())

    @Query("SELECT * FROM sessions WHERE id = :id") suspend fun get(id: Long): Session?

    /** Every session, oldest first. */
    @Query("SELECT * FROM sessions ORDER BY startWallMs, id") suspend fun allOldestFirst(): List<Session>
    @Query("SELECT * FROM sessions WHERE id = :id") fun observe(id: Long): Flow<Session?>

    @Query(
        """SELECT s.*,
             (SELECT COUNT(*) FROM finds f WHERE f.sessionId = s.id) AS findCount,
             (SELECT COUNT(*) FROM events e WHERE e.sessionId = s.id AND e.kind != 'device_dose') AS eventCount
           FROM sessions s ORDER BY s.startWallMs DESC""",
    )
    fun observeSummaries(): Flow<List<SessionSummary>>

    @Query("SELECT * FROM sessions WHERE endWallMs IS NULL ORDER BY startWallMs")
    suspend fun unfinished(): List<Session>

    /** Ids of all closed sessions, newest first (stats recompute, see `SessionStatsMigration`). */
    @Query("SELECT id FROM sessions WHERE endWallMs IS NOT NULL ORDER BY startWallMs DESC, id DESC")
    suspend fun finishedIds(): List<Long>

    /** Links (or, with null, unlinks) the session with this uuid to a group outing (schema v13). */
    @Query("UPDATE sessions SET groupOutingId = :outingId WHERE uuid = :uuid")
    suspend fun setGroupOuting(uuid: String, outingId: String?)

    /** Sessions of the user that took part in a group outing, newest first (Records shows them with a Group chip). */
    @Query("SELECT * FROM sessions WHERE groupOutingId IS NOT NULL ORDER BY startWallMs DESC")
    fun observeGroupSessions(): Flow<List<Session>>

    @Query("SELECT * FROM sessions WHERE groupOutingId = :outingId ORDER BY startWallMs")
    suspend fun forGroupOuting(outingId: String): List<Session>

    /** Sessions merged from shared trips (the map draws their tracks under "Shared trips"). */
    @Query("SELECT id, originTripUuid AS tripUuid, COALESCE(originLabel, '') AS label FROM sessions WHERE originTripUuid IS NOT NULL ORDER BY startWallMs")
    fun observeOriginSessions(): Flow<List<OriginSession>>

    @Query(
        """UPDATE sessions SET maxDoseRate = :maxDose, maxCps = :maxCps, sessionDoseMicroSv = :dose,
           distanceM = :distanceM, sampleCount = :count WHERE id = :id""",
    )
    suspend fun updateStats(id: Long, maxDose: Double, maxCps: Double, dose: Double, distanceM: Double, count: Int)

    @Query("UPDATE sessions SET endWallMs = :endWallMs WHERE id = :id")
    suspend fun setEnd(id: Long, endWallMs: Long)

    /** Marks a (crash-recovered) session as recording again. */
    @Query("UPDATE sessions SET endWallMs = NULL WHERE id = :id")
    suspend fun reopen(id: Long)

    /** The most recently started session. */
    @Query("SELECT * FROM sessions ORDER BY startWallMs DESC, id DESC LIMIT 1")
    suspend fun latest(): Session?

    @Query(
        """UPDATE sessions SET backgroundCps = :cps, backgroundMicroSvH = :microSvH,
           backgroundCapturedAt = :capturedAt WHERE id = :id""",
    )
    suspend fun setBackground(id: Long, cps: Double?, microSvH: Double?, capturedAt: Long?)

    @Query("UPDATE sessions SET name = :name, note = :note WHERE id = :id")
    suspend fun rename(id: Long, name: String, note: String)

    @Query("UPDATE sessions SET isPrivate = :isPrivate WHERE id = :id")
    suspend fun setPrivate(id: Long, isPrivate: Boolean)

    @Query("DELETE FROM sessions WHERE id = :id") suspend fun delete(id: Long): Int
    @Query("SELECT COUNT(*) FROM sessions") suspend fun count(): Int

    /** Ids of the sessions whose `uuid` is in [uuids] (keep the list below SQLite's variable limit). */
    @Query("SELECT id, uuid FROM sessions WHERE uuid IN (:uuids)")
    suspend fun idsForUuids(uuids: List<String>): List<UuidId>
}

@Dao
interface SampleDao {
    @Insert suspend fun insertAll(samples: List<SamplePoint>)

    @Query("SELECT * FROM samples WHERE sessionId = :sessionId ORDER BY wallMs, rowId")
    suspend fun all(sessionId: Long): List<SamplePoint>

    /** Keyset pagination for streaming exports: rows with rowId > [afterRowId], in insertion order. */
    @Query("SELECT * FROM samples WHERE sessionId = :sessionId AND rowId > :afterRowId ORDER BY rowId LIMIT :limit")
    suspend fun page(sessionId: Long, afterRowId: Long, limit: Int): List<SamplePoint>

    @Query("SELECT * FROM samples WHERE sessionId = :sessionId AND wallMs BETWEEN :fromMs AND :toMs ORDER BY wallMs, rowId")
    fun observeRange(sessionId: Long, fromMs: Long, toMs: Long): Flow<List<SamplePoint>>

    @Query(
        """SELECT (wallMs - :fromMs) / :bucketMs AS bucket, MIN(wallMs) AS wallMs,
             AVG(cps) AS cpsAvg, MIN(cps) AS cpsMin, MAX(cps) AS cpsMax,
             AVG(doseRateMicroSvH) AS doseAvg, MIN(doseRateMicroSvH) AS doseMin, MAX(doseRateMicroSvH) AS doseMax,
             COUNT(*) AS n
           FROM samples WHERE sessionId = :sessionId AND wallMs BETWEEN :fromMs AND :toMs
           GROUP BY bucket ORDER BY bucket""",
    )
    fun observeDownsampled(sessionId: Long, fromMs: Long, toMs: Long, bucketMs: Long): Flow<List<ChartPoint>>

    @Query(
        """SELECT (wallMs - :fromMs) / :bucketMs AS bucket, MIN(wallMs) AS wallMs,
             AVG(cps) AS cpsAvg, MIN(cps) AS cpsMin, MAX(cps) AS cpsMax,
             AVG(doseRateMicroSvH) AS doseAvg, MIN(doseRateMicroSvH) AS doseMin, MAX(doseRateMicroSvH) AS doseMax,
             COUNT(*) AS n
           FROM samples WHERE sessionId = :sessionId AND wallMs BETWEEN :fromMs AND :toMs
           GROUP BY bucket ORDER BY bucket""",
    )
    suspend fun downsample(sessionId: Long, fromMs: Long, toMs: Long, bucketMs: Long): List<ChartPoint>

    /** Grid aggregation; cell indices are offset so they are always non-negative. */
    @Query(
        """SELECT CAST((lat + 90.0) / :cellDegLat AS INTEGER) AS cellLat,
                  CAST((lon + 180.0) / :cellDegLon AS INTEGER) AS cellLon,
                  AVG(lat) AS lat, AVG(lon) AS lon,
                  MAX(doseRateMicroSvH) AS doseMax, AVG(doseRateMicroSvH) AS doseAvg,
                  MAX(cps) AS cpsMax, AVG(cps) AS cpsAvg, COUNT(*) AS n
           FROM samples
           WHERE sessionId = :sessionId AND lat IS NOT NULL AND lon IS NOT NULL
                 AND (accuracyM IS NULL OR accuracyM <= :maxAccuracyM)
           GROUP BY cellLat, cellLon""",
    )
    fun observeHeatCells(sessionId: Long, cellDegLat: Double, cellDegLon: Double, maxAccuracyM: Float): Flow<List<HeatCell>>

    @Query(
        """SELECT COUNT(*) AS n, MAX(wallMs) AS maxWallMs, MAX(doseRateMicroSvH) AS maxDose, MAX(cps) AS maxCps
           FROM samples WHERE sessionId = :sessionId""",
    )
    suspend fun aggregate(sessionId: Long): SessionAggregate

    @Query("SELECT MIN(wallMs) FROM samples WHERE sessionId = :sessionId") suspend fun firstWallMs(sessionId: Long): Long?
    @Query("SELECT MAX(wallMs) FROM samples WHERE sessionId = :sessionId") suspend fun lastWallMs(sessionId: Long): Long?
    @Query("SELECT COUNT(*) FROM samples WHERE sessionId = :sessionId") suspend fun count(sessionId: Long): Int
}

@Dao
interface EventDao {
    @Insert suspend fun insertAll(events: List<SessionEvent>)
    @Insert suspend fun insert(event: SessionEvent): Long

    @Query("SELECT * FROM events WHERE sessionId = :sessionId ORDER BY wallMs, id")
    fun observe(sessionId: Long): Flow<List<SessionEvent>>

    @Query("SELECT * FROM events WHERE sessionId = :sessionId ORDER BY wallMs, id")
    suspend fun all(sessionId: Long): List<SessionEvent>

    /** Kind of the last event written to a session (insertion order), or null. */
    @Query("SELECT kind FROM events WHERE sessionId = :sessionId ORDER BY id DESC LIMIT 1")
    suspend fun lastKind(sessionId: Long): String?

    /** Finds an existing session whose event payload matches [pattern] (e.g. imported content-hash dedupe). */
    @Query("SELECT sessionId FROM events WHERE kind = :kind AND payload LIKE :pattern LIMIT 1")
    suspend fun findSessionByPayload(kind: String, pattern: String): Long?

    /** Time and payload of every event of [kind] in all sessions, per session in time order (the personal dose log). */
    @Query("SELECT sessionId, wallMs, payload FROM events WHERE kind = :kind ORDER BY sessionId, wallMs, id")
    suspend fun payloadsOfKind(kind: String): List<EventPayloadRow>

    @Query("SELECT DISTINCT sessionId FROM events WHERE kind = :kind")
    suspend fun sessionIdsWithKind(kind: String): List<Long>
}

@Dao
interface FindDao {
    @Insert suspend fun insert(find: Find): Long
    @Update suspend fun update(find: Find)
    @Query("SELECT * FROM finds WHERE id = :id") suspend fun get(id: Long): Find?
    @Query("DELETE FROM finds WHERE id = :id") suspend fun delete(id: Long): Int

    @Transaction @Query("SELECT * FROM finds WHERE id = :id")
    fun observeWithRock(id: Long): Flow<FindWithRock?>

    @Transaction @Query("SELECT * FROM finds WHERE sessionId = :sessionId ORDER BY wallMs")
    fun observeForSession(sessionId: Long): Flow<List<FindWithRock>>

    @Query("SELECT * FROM finds WHERE sessionId = :sessionId") suspend fun forSession(sessionId: Long): List<Find>

    /** The user's own Private finds (not shared with the group, not public) made during the outing's linked survey sessions. */
    @Query(
        "SELECT * FROM finds WHERE isPrivate = 1 AND shareWithGroup = 0 AND originTripUuid IS NULL " +
            "AND sessionId IN (SELECT id FROM sessions WHERE groupOutingId = :outingHex) ORDER BY wallMs",
    )
    suspend fun privateOfOuting(outingHex: String): List<Find>

    @Transaction @Query("SELECT * FROM finds ORDER BY wallMs DESC")
    fun observeNewest(): Flow<List<FindWithRock>>

    @Transaction @Query("SELECT * FROM finds ORDER BY peakDoseRate DESC, wallMs DESC")
    fun observeByPeakDose(): Flow<List<FindWithRock>>

    @Transaction @Query("SELECT * FROM finds ORDER BY ratio IS NULL, ratio DESC, peakDoseRate DESC")
    fun observeByRatio(): Flow<List<FindWithRock>>

    @Transaction
    @Query(
        """SELECT f.* FROM finds f LEFT JOIN rock_measurements r ON r.id = f.rockMeasurementId
           ORDER BY r.score IS NULL, r.score DESC, f.peakDoseRate DESC""",
    )
    fun observeByScore(): Flow<List<FindWithRock>>

    @Query("SELECT photoPaths FROM finds") suspend fun allPhotoPaths(): List<String>

    @Query("UPDATE finds SET rockMeasurementId = NULL WHERE rockMeasurementId = :rockId")
    suspend fun unlinkRock(rockId: Long)

    @Query("UPDATE finds SET spectrumId = NULL WHERE spectrumId = :spectrumId")
    suspend fun unlinkSpectrum(spectrumId: Long)

    @Query("UPDATE finds SET rockMeasurementId = :rockId WHERE id = :findId")
    suspend fun setRockLink(findId: Long, rockId: Long)

    @Query("UPDATE finds SET rockMeasurementId = NULL WHERE rockMeasurementId = :rockId AND id <> :findId")
    suspend fun unlinkRockFromOthers(rockId: Long, findId: Long)

    @Query("UPDATE finds SET spectrumId = :spectrumId WHERE id = :findId")
    suspend fun setSpectrumLink(findId: Long, spectrumId: Long)

    @Query("UPDATE finds SET spectrumId = NULL WHERE spectrumId = :spectrumId AND id <> :findId")
    suspend fun unlinkSpectrumFromOthers(spectrumId: Long, findId: Long)

    /** Makes [rockId] the primary measurement of [findId] only (call inside a transaction). */
    @Transaction
    suspend fun linkRock(findId: Long, rockId: Long) {
        unlinkRockFromOthers(rockId, findId)
        setRockLink(findId, rockId)
    }

    /** Makes [spectrumId] the spectrum of [findId] only. */
    @Transaction
    suspend fun linkSpectrum(findId: Long, spectrumId: Long) {
        unlinkSpectrumFromOthers(spectrumId, findId)
        setSpectrumLink(findId, spectrumId)
    }

    @Query("SELECT COUNT(*) FROM finds") suspend fun count(): Int

    /** The shared trips that merged finds came from. */
    @Query("SELECT DISTINCT originTripUuid AS uuid, COALESCE(originLabel, '') AS label FROM finds WHERE originTripUuid IS NOT NULL ORDER BY label")
    fun observeOriginTrips(): Flow<List<OriginTrip>>

    /** Ids of the finds whose `uuid` is in [uuids] (keep the list below SQLite's variable limit). */
    @Query("SELECT id, uuid FROM finds WHERE uuid IN (:uuids)")
    suspend fun idsForUuids(uuids: List<String>): List<UuidId>
}

@Dao
interface VoiceNoteDao {
    @Insert suspend fun insert(note: VoiceNote): Long
    @Query("SELECT * FROM voice_notes WHERE id = :id") suspend fun get(id: Long): VoiceNote?
    @Query("SELECT * FROM voice_notes WHERE findId = :findId ORDER BY createdAtWallMs, id")
    fun observeForFind(findId: Long): Flow<List<VoiceNote>>
    @Query("SELECT * FROM voice_notes WHERE findId = :findId ORDER BY createdAtWallMs, id")
    suspend fun forFind(findId: Long): List<VoiceNote>
    @Query("SELECT COUNT(*) FROM voice_notes WHERE findId = :findId") suspend fun countForFind(findId: Long): Int
    @Query("UPDATE voice_notes SET label = :label WHERE id = :id") suspend fun setLabel(id: Long, label: String): Int
    @Query("DELETE FROM voice_notes WHERE id = :id") suspend fun delete(id: Long): Int
    @Query("DELETE FROM voice_notes WHERE findId = :findId") suspend fun deleteForFind(findId: Long): Int
    @Query("SELECT fileName FROM voice_notes") suspend fun allFileNames(): List<String>
    @Query("SELECT uuid FROM voice_notes WHERE uuid IN (:uuids)") suspend fun existingUuids(uuids: List<String>): List<String>
    @Query("SELECT COUNT(*) FROM voice_notes") suspend fun count(): Int
}

@Dao
interface RockDao {
    /** Raw insert; prefer [insert], which guarantees a non-blank `deviceKey`. */
    @Insert suspend fun insertRow(m: RockMeasurement): Long

    /** Raw update; prefer [update], which guarantees a non-blank `deviceKey`. */
    @Update suspend fun updateRow(m: RockMeasurement)

    /** Inserts [m]; a blank [RockMeasurement.deviceKey] is stored as its `deviceSerial` (see [withDeviceKey]). */
    suspend fun insert(m: RockMeasurement): Long = insertRow(m.withDeviceKey())

    /**
     * Updates [m]; a blank [RockMeasurement.deviceKey] is stored as its `deviceSerial` (a caller holding the object
     * it passed to insert — key still blank — never wipes the stored key).
     */
    suspend fun update(m: RockMeasurement) = updateRow(m.withDeviceKey())
    @Query("SELECT * FROM rock_measurements WHERE id = :id") suspend fun get(id: Long): RockMeasurement?
    @Query("DELETE FROM rock_measurements WHERE id = :id") suspend fun delete(id: Long): Int
    @Query("DELETE FROM rock_measurements WHERE findId = :findId") suspend fun deleteForFind(findId: Long): Int

    @Query("SELECT * FROM rock_measurements WHERE findId = :findId ORDER BY wallMs DESC")
    fun observeForFind(findId: Long): Flow<List<RockMeasurement>>

    @Query("SELECT * FROM rock_measurements WHERE (:onlySettled = 0 OR settled = 1) ORDER BY score DESC, wallMs DESC")
    fun observeByScore(onlySettled: Boolean): Flow<List<RockMeasurement>>

    @Query("SELECT * FROM rock_measurements WHERE (:onlySettled = 0 OR settled = 1) ORDER BY contactMicroSvH DESC, wallMs DESC")
    fun observeByContactDose(onlySettled: Boolean): Flow<List<RockMeasurement>>

    @Query("SELECT * FROM rock_measurements WHERE (:onlySettled = 0 OR settled = 1) ORDER BY ratio DESC, wallMs DESC")
    fun observeByRatio(onlySettled: Boolean): Flow<List<RockMeasurement>>

    @Query("SELECT * FROM rock_measurements WHERE (:onlySettled = 0 OR settled = 1) ORDER BY wallMs DESC")
    fun observeNewest(onlySettled: Boolean): Flow<List<RockMeasurement>>

    @Query("SELECT COUNT(*) FROM rock_measurements") suspend fun count(): Int

    /**
     * Measurements in leaderboard order (known background first, then score), optionally only standard ones and only
     * one protocol geometry ([geometry] null = all).
     */
    @Query(
        "SELECT * FROM rock_measurements WHERE (:onlyCompliant = 0 OR compliant = 1) AND (:geometry IS NULL OR geometry = :geometry) " +
            "ORDER BY backgroundKnown DESC, score DESC, wallMs DESC",
    )
    suspend fun rankingSnapshot(onlyCompliant: Boolean, geometry: String? = null): List<RockMeasurement>
}

@Dao
interface SpectrumDao {
    /** Raw insert; prefer [insert], which guarantees a non-blank `deviceKey`. */
    @Insert suspend fun insertRow(s: SpectrumSnapshot): Long

    /** Raw update; prefer [update], which guarantees a non-blank `deviceKey`. */
    @Update suspend fun updateRow(s: SpectrumSnapshot)

    /** Inserts [s]; a blank [SpectrumSnapshot.deviceKey] is stored as its `deviceSerial` (see [withDeviceKey]). */
    suspend fun insert(s: SpectrumSnapshot): Long = insertRow(s.withDeviceKey())

    /** Updates [s]; a blank [SpectrumSnapshot.deviceKey] is stored as its `deviceSerial`. */
    suspend fun update(s: SpectrumSnapshot) = updateRow(s.withDeviceKey())
    @Query("SELECT * FROM spectra WHERE id = :id") suspend fun get(id: Long): SpectrumSnapshot?
    @Query("DELETE FROM spectra WHERE id = :id") suspend fun delete(id: Long): Int
    @Query("SELECT id FROM spectra WHERE findId = :findId") suspend fun idsForFind(findId: Long): List<Long>

    /** The owning find of a spectrum (null if unowned or missing). */
    @Query("SELECT findId FROM spectra WHERE id = :id") suspend fun findIdOf(id: Long): Long?

    @Query(
        """SELECT id, uuid, sessionId, findId, startWallMs, endWallMs, realTimeS, liveTimeS, channels, totalCounts,
             deviceSerial, deviceModel, name, note, isBackground, deviceDriver, deviceKey
           FROM spectra ORDER BY endWallMs DESC, id DESC""",
    )
    fun observeSummaries(): Flow<List<SpectrumSummary>>

    @Query(
        """SELECT id, uuid, sessionId, findId, startWallMs, endWallMs, realTimeS, liveTimeS, channels, totalCounts,
             deviceSerial, deviceModel, name, note, isBackground, deviceDriver, deviceKey
           FROM spectra WHERE findId = :findId ORDER BY endWallMs DESC, id DESC""",
    )
    fun observeSummariesForFind(findId: Long): Flow<List<SpectrumSummary>>

    /**
     * Most recent background spectrum of the detector with storage key [deviceKey] (null = any detector). Matches
     * `deviceKey`, not `deviceSerial`: two drivers may report the same serial.
     */
    @Query(
        """SELECT * FROM spectra WHERE isBackground = 1 AND (:deviceKey IS NULL OR deviceKey = :deviceKey)
           ORDER BY endWallMs DESC LIMIT 1""",
    )
    suspend fun latestBackground(deviceKey: String?): SpectrumSnapshot?

    /**
     * Makes spectrum [id] the only background of its detector (same `deviceKey`): flips just the flag column (a
     * full-row update would rewrite every counts BLOB). Returns the rows changed (0 if [id] does not exist).
     */
    @Query(
        """UPDATE spectra SET isBackground = CASE WHEN id = :id THEN 1 ELSE 0 END
           WHERE deviceKey = (SELECT deviceKey FROM spectra WHERE id = :id) AND (isBackground = 1 OR id = :id)""",
    )
    suspend fun setOnlyBackground(id: Long): Int

    @Query("UPDATE spectra SET name = :name, note = :note WHERE id = :id")
    suspend fun rename(id: Long, name: String, note: String)

    @Query("SELECT COUNT(*) FROM spectra") suspend fun count(): Int

    /** Ids of the spectra whose `uuid` is in [uuids] (keep the list below SQLite's variable limit). */
    @Query("SELECT id, uuid FROM spectra WHERE uuid IN (:uuids)")
    suspend fun idsForUuids(uuids: List<String>): List<UuidId>
}
