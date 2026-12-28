package app.fieldtick.data.db

import android.content.Context
import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.AutoMigrationSpec
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * The FieldTick database.
 *
 * ## Migration strategy (read before bumping [VERSION])
 * - Field data is irreplaceable: **never** use `fallbackToDestructiveMigration`.
 * - Every version's schema JSON is exported to `core/data/schemas/` and must be committed.
 * - Prefer `@AutoMigration(from = N, to = N + 1)` in [Database.autoMigrations] for additive changes
 *   (new nullable/defaulted columns, new tables, new indices). Use an `AutoMigrationSpec` for renames/deletes.
 * - Anything else gets a hand-written [Migration] appended to [MIGRATIONS], plus a
 *   `MigrationTestHelper` test (see `DatabaseMigrationTest`) that migrates from the previous
 *   exported schema and validates.
 * - Backups record [VERSION]; restore refuses archives from a *newer* schema (see BackupSource).
 *
 * ## History
 * - v1: initial schema.
 * - v2: `rock_measurements.backgroundKnown` (auto-migration; old rows derived in [Migration1To2]).
 * - v3: standard rock protocol metadata on `rock_measurements` (protocolVersion, compliant, protocolFlags, geometry,
 *   case/bag, durations, background source/age, spectrum id, isotope-window rates …). Purely additive
 *   auto-migration: old rows read as quick, non-standard measurements (protocolVersion NULL, compliant 0).
 * - v4: vendor-neutral detector identity. `sessions`, `rock_measurements` and `spectra` gain `deviceDriver`
 *   (NOT NULL DEFAULT 'radiacode') and `deviceKey` (NOT NULL DEFAULT '', the driver's storage key used for
 *   per-device lookups; [Migration3To4] sets it to `deviceSerial` for old rows); `sessions.firmwareBuild`
 *   (nullable); index `spectra(deviceKey, isBackground)`. `deviceSerial` stays the display/export value.
 * - v5: `custom_map_layers` stores reusable imported geographic content and its original XML (as a BLOB).
 * - v6: the layer payload moves out of the BLOB into `filesDir/map-layers/<fileName>` ([Migration5To6]):
 *   Android cursors cannot read rows larger than ~2 MiB, so big layers imported but could never load.
 *   `xml` is replaced by `fileName`, `sizeBytes` and (only for rows that could not be moved) `legacyXml`.
 * - v7: `heat_cells` + `heat_state`, the derived cache of the all-surveys heat map (purely additive auto-migration;
 *   an empty cache is filled lazily from `samples`, so no data conversion is needed).
 * - v8: shared trips. `sessions` and `finds` gain nullable `originTripUuid` / `originLabel` (purely additive
 *   auto-migration): rows merged from a `.fieldtick` trip file carry the trip's UUID and a "Title · Author" label for the
 *   "From …" badge. Existing rows read as the user's own (NULL).
 * - v9: `voice_notes` (spoken notes on finds; the audio lives in `filesDir/voice-notes`). Purely additive auto-migration: a new
 *   table with a CASCADE foreign key to `finds`, so existing finds simply have no notes.
 * - v10: `samples.pressureHpa` (nullable): the phone barometer's reading while recording, for the elevation profile
 *   (barometric altitude is far steadier than GNSS altitude). Additive auto-migration; old samples read NULL.
 * - v11: `check_sources` + `check_runs`, the detector check-source log (purely additive auto-migration: two new tables,
 *   `check_runs` has a CASCADE foreign key to `check_sources`), so existing databases simply have no sources.
 * - v12: coverage and sweep helper: `coverage_cells` (+ `coverage_state`), a derived cache of the ground the detector's footprint swept,
 *   filled lazily from `samples`, and `survey_areas`, the user's areas of interest with the running sweep. Purely additive
 *   auto-migration (new tables; `coverage_cells` has a CASCADE foreign key to `sessions`).
 * - v13: group mode (docs/design/GROUP_MODE.md): the `group_*` tables (groups, members, outings, the founding roster, the replicated event log, seq reservations, equivocation evidence, projections of tracks/finds/coverage/sweep, blobs, hlc meta) and
 *   `sessions.groupOutingId` (nullable, indexed). Purely additive auto-migration; no foreign keys. These tables never
 *   leave the device: backups and restores clear them (see [app.fieldtick.data.group.GroupDataGuard]).
 * - v14: area management (docs/design/COVERAGE_SWEEP.md, "Area management"): `survey_areas` gains `kind`, the circle's centre and
 *   radius, `lastSweptWallMs`, `elevationSamples` (altitudes of a boundary walk), `sweepPlan` (the running sweep's generated
 *   lines) and `groupProposerHex`. Purely additive auto-migration: every column is nullable or defaulted.
 * - v15: three-level find visibility: `finds.shareWithGroup` (default 0). With the existing `isPrivate` it encodes Private
 *   (isPrivate, not shared), Group (isPrivate + shareWithGroup) and Public (not isPrivate), so every existing row keeps
 *   its meaning: private stays Private, public stays Public. Purely additive auto-migration.
 * - v16: group photo transfer and durable group state: `group_blobs` gains `received` (resume offset), `own`, `lastUsedMs` (eviction
 *   order) and `kind` (thumbnail or full photo), all defaulted; new table `group_kv` (small per-group durable values: rekeyed
 *   departures, presence high-water, late admits; never leaves the device). Purely additive auto-migration.
 * - v17: `outing_archives`, the non-secret summary of group outings (display names, shared finds, per-member totals; pseudonymous keys)
 *   so past leaderboards survive a backup and a restore. A normal table, NOT a `group_*` table (those are cleared by backups). Purely additive
 *   auto-migration (one new table).
 * - v18: energy calibration provenance on `spectra`: `a3` (REAL NOT NULL DEFAULT 0, the cubic term of the KC761's
 *   calibration, previously dropped) and `calSource`, `calId`, `calVersion`, `calCreatedWallMs`,
 *   `calDeviceCoefficients` (nullable) plus `calStale` (NOT NULL DEFAULT 0): whether a0..a3 are the detector's own or an
 *   in-app calibration (which version, made when, stale or not) and what the detector itself reported. Purely additive
 *   auto-migration: existing rows read a3 = 0 and "not recorded"; backups from v17 and older restore through it.
 * - v19: `group_finds` is keyed by `(outingId, findUuid)` instead of `findUuid`: a find shared in two outings has one projection per
 *   outing (before, the second outing's copy replaced the first). Auto-migration (Room recreates the table and copies every row;
 *   `findUuid` was unique, so no row collides). Group tables never leave the device, so no backup carries the old key.
 * - v20: `group_finds` gets an index on `findUuid` (the kept-copy lookup of every find upsert scanned the table since v19) instead of
 *   the one on `outingId`, which duplicated the key's first column; `group_events` loses its unused `(groupId, type, hlcMs)` index
 *   (compacted rows stay for good, so every byte per row counts). Index-only auto-migration; no row changes.
 * - v21: `session_spectra`, the spectrum along the walk (one row per ~20 s slice of a recording: the counts gathered in the slice as a
 *   compressed BLOB, its times, calibration and flags; CASCADE foreign key to `sessions`, index `(sessionId, startWallMs)`).
 *   Purely additive auto-migration (one new table): existing sessions simply have no slices.
 */
@Database(
    entities = [Session::class, SamplePoint::class, SessionEvent::class, Find::class, RockMeasurement::class, SpectrumSnapshot::class, CustomMapLayerRecord::class, HeatCellRow::class, HeatState::class, VoiceNote::class, CheckSourceRecord::class, CheckRunRecord::class, CoverageCellRow::class, CoverageState::class, CoverageRemoteRow::class, SurveyArea::class, GroupRow::class, GroupMemberRow::class, GroupOutingRow::class, GroupEventRow::class, GroupSeqRow::class, GroupEquivocationRow::class, GroupTrackPointRow::class, GroupFindRow::class, GroupCoverageRow::class, GroupSweepRow::class, GroupBlobRow::class, GroupKvRow::class, GroupMetaRow::class, GroupSeedRow::class, OutingArchiveRow::class, SessionSpectrumRow::class],
    version = FieldTickDatabase.VERSION,
    exportSchema = true,
    autoMigrations = [
        AutoMigration(from = 1, to = 2, spec = FieldTickDatabase.Migration1To2::class),
        AutoMigration(from = 2, to = 3),
        AutoMigration(from = 3, to = 4, spec = FieldTickDatabase.Migration3To4::class),
        AutoMigration(from = 4, to = 5),
        AutoMigration(from = 6, to = 7),
        AutoMigration(from = 7, to = 8),
        AutoMigration(from = 8, to = 9),
        AutoMigration(from = 9, to = 10),
        AutoMigration(from = 10, to = 11),
        AutoMigration(from = 11, to = 12),
        AutoMigration(from = 12, to = 13),
        AutoMigration(from = 13, to = 14),
        AutoMigration(from = 14, to = 15),
        AutoMigration(from = 15, to = 16),
        AutoMigration(from = 16, to = 17),
        AutoMigration(from = 17, to = 18),
        AutoMigration(from = 18, to = 19),
        AutoMigration(from = 19, to = 20),
        AutoMigration(from = 20, to = 21),
    ],
)
@TypeConverters(Converters::class)
abstract class FieldTickDatabase : RoomDatabase() {
    abstract fun sessionDao(): SessionDao
    abstract fun sampleDao(): SampleDao
    abstract fun eventDao(): EventDao
    abstract fun findDao(): FindDao
    abstract fun rockDao(): RockDao
    abstract fun spectrumDao(): SpectrumDao
    abstract fun customMapLayerDao(): CustomMapLayerDao
    abstract fun heatDao(): HeatDao
    abstract fun voiceNoteDao(): VoiceNoteDao
    abstract fun checkSourceDao(): CheckSourceDao
    abstract fun coverageDao(): CoverageDao
    abstract fun groupDao(): GroupDao
    abstract fun outingArchiveDao(): OutingArchiveDao
    abstract fun sessionSpectrumDao(): SessionSpectrumDao

    /**
     * v1 → v2: adds `rock_measurements.backgroundKnown` (default 0) and derives it for existing rows — the v1
     * writer stored `ratio = 0` and `backgroundCps = 0` when no background was known.
     */
    class Migration1To2 : AutoMigrationSpec {
        override fun onPostMigrate(db: SupportSQLiteDatabase) {
            db.execSQL("UPDATE rock_measurements SET backgroundKnown = 1 WHERE ratio > 0 AND backgroundCps > 0")
        }
    }

    /**
     * v3 → v4: adds `deviceDriver` / `deviceKey` (and `sessions.firmwareBuild`). Every pre-v4 row came from a
     * RadiaCode (or the simulator), whose storage key is the bare serial, so `deviceKey = deviceSerial`.
     * The built-in simulator had a fixed, unique serial before driver identities were persisted; retain that
     * identity instead of labelling all simulator rows as physical RadiaCode hardware.
     */
    class Migration3To4 : AutoMigrationSpec {
        override fun onPostMigrate(db: SupportSQLiteDatabase) {
            for (table in listOf("sessions", "rock_measurements", "spectra")) {
                db.execSQL("UPDATE $table SET deviceKey = deviceSerial")
                db.execSQL(
                    "UPDATE $table SET deviceDriver = 'simulator' " +
                        "WHERE deviceSerial = 'RC-110-000001' " +
                        "OR lower(deviceModel) LIKE '%simulator%' OR lower(deviceSerial) LIKE '%simulator%'",
                )
            }
        }
    }

    /**
     * v5 → v6: moves every `custom_map_layers.xml` BLOB into a file. The BLOB is never loaded through a
     * cursor (a CursorWindow holds ~2 MiB): its length is read, then it is copied in [CHUNK_BYTES] pieces with
     * `substr(xml, offset, length)`. A row that cannot be moved (disk full, out of memory, SQLite error) keeps
     * its record - `fileName` stays blank so the layer is shown as failed - and its bytes are kept in
     * `legacyXml` by a native copy, so nothing is lost and the migration never throws for a single layer.
     * File names carry a random suffix so a validation run on a copy of a backup can never overwrite the files
     * of the live database.
     */
    class Migration5To6(private val layersDir: File?) : Migration(5, 6) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `custom_map_layers_new` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`contentHash` TEXT NOT NULL, `name` TEXT NOT NULL, `sourceLabel` TEXT NOT NULL, " +
                    "`fileName` TEXT NOT NULL, `sizeBytes` INTEGER NOT NULL, `createdAtWallMs` INTEGER NOT NULL, " +
                    "`visible` INTEGER NOT NULL, `legacyXml` BLOB)",
            )
            db.execSQL(
                "INSERT INTO custom_map_layers_new (id, contentHash, name, sourceLabel, fileName, sizeBytes, createdAtWallMs, visible) " +
                    "SELECT id, contentHash, name, sourceLabel, '', COALESCE(length(xml), 0), createdAtWallMs, visible FROM custom_map_layers",
            )
            val rows = ArrayList<Pair<Long, Long>>()
            db.query("SELECT id, COALESCE(length(xml), 0) FROM custom_map_layers").use { c ->
                while (c.moveToNext()) rows += c.getLong(0) to c.getLong(1)
            }
            val dir = layersDir ?: db.path?.let { File(File(it).absoluteFile.parentFile?.parentFile, "files/map-layers") }
            for ((id, length) in rows) {
                val name = "legacy-$id-${UUID.randomUUID().toString().take(8)}.gpx"
                val moved = dir != null && try {
                    moveBlob(db, id, length, File(dir, name))
                    true
                } catch (e: Throwable) {
                    // OutOfMemoryError inside SQLite's native allocation surfaces as SQLiteException/OOM. (dir is non-null here: `&&`.)
                    File(dir, name).delete()
                    File(dir, "$name.part").delete()
                    false
                }
                if (moved) {
                    db.execSQL("UPDATE custom_map_layers_new SET fileName = ? WHERE id = ?", arrayOf<Any?>(name, id))
                } else {
                    db.execSQL(
                        "UPDATE custom_map_layers_new SET legacyXml = (SELECT xml FROM custom_map_layers WHERE id = ?) WHERE id = ?",
                        arrayOf<Any?>(id, id),
                    )
                }
            }
            db.execSQL("DROP TABLE custom_map_layers")
            db.execSQL("ALTER TABLE custom_map_layers_new RENAME TO custom_map_layers")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_custom_map_layers_contentHash` ON `custom_map_layers` (`contentHash`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_custom_map_layers_createdAtWallMs` ON `custom_map_layers` (`createdAtWallMs`)")
        }

        private fun moveBlob(db: SupportSQLiteDatabase, id: Long, length: Long, target: File) {
            val dir = target.parentFile ?: throw IOException("No directory for $target")
            if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) throw IOException("Cannot create $dir")
            val part = File(dir, target.name + ".part")
            part.outputStream().use { out ->
                var offset = 0L
                while (offset < length) {
                    val want = minOf(CHUNK_BYTES.toLong(), length - offset)
                    // substr on a BLOB counts bytes, 1-based.
                    val chunk = db.query(
                        "SELECT substr(xml, ?, ?) FROM custom_map_layers WHERE id = ?",
                        arrayOf<Any?>(offset + 1, want, id),
                    ).use { c -> if (c.moveToFirst()) c.getBlob(0) else null }
                    if (chunk == null || chunk.size.toLong() != want) throw IOException("Short read at $offset of $length")
                    out.write(chunk)
                    offset += want
                }
            }
            if (!part.renameTo(target)) throw IOException("Cannot move $part")
        }

        companion object {
            /** Well below the 2 MiB CursorWindow so one chunk plus row overhead always fits. */
            const val CHUNK_BYTES = 1024 * 1024
        }
    }

    companion object {
        const val VERSION = 21
        const val NAME = "fieldtick.db"

        /**
         * Manual migrations, in order (v1 → v4 are [AutoMigration]s). [Migration5To6] here resolves the map-layers
         * directory from the database location (`<app>/databases/x.db` → `<app>/files/map-layers`), which is
         * what production uses; [build] passes the directory explicitly.
         */
        val MIGRATIONS: Array<Migration> = arrayOf(Migration5To6(null))

        fun migrations(layersDir: File): Array<Migration> = arrayOf(Migration5To6(layersDir))

        /** Builds the on-disk database (WAL). Call once per process; see [app.fieldtick.data.FieldTickData]. */
        fun build(
            context: Context,
            name: String = NAME,
            layersDir: File = File(context.filesDir, "map-layers"),
        ): FieldTickDatabase =
            Room.databaseBuilder(context.applicationContext, FieldTickDatabase::class.java, name)
                .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                .addMigrations(*migrations(layersDir))
                .addCallback(DurableSyncCallback)
                .build()

        /**
         * Group mode reserves sequence numbers (and thereby AES-GCM nonces) in this database: a reservation lost to
         * a power cut would let a restarted writer reuse a nonce. SQLite has no per-table durability, so
         * `synchronous=FULL` applies to the whole database (a few percent slower sample writes under WAL).
         */
        internal val DurableSyncCallback = object : Callback() {
            override fun onOpen(db: SupportSQLiteDatabase) {
                db.query("PRAGMA synchronous=FULL").use { it.moveToFirst() }
            }
        }

        /** In-memory database for tests/previews. */
        fun inMemory(context: Context): FieldTickDatabase =
            Room.inMemoryDatabaseBuilder(context.applicationContext, FieldTickDatabase::class.java)
                .allowMainThreadQueries()
                .build()
    }
}
