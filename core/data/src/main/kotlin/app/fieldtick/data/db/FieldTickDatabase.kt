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
 * - v5: `custom_map_layers` stores reusable imported geographic content and its original XML.
 */
@Database(
    entities = [Session::class, SamplePoint::class, SessionEvent::class, Find::class, RockMeasurement::class, SpectrumSnapshot::class, CustomMapLayerRecord::class],
    version = FieldTickDatabase.VERSION,
    exportSchema = true,
    autoMigrations = [
        AutoMigration(from = 1, to = 2, spec = FieldTickDatabase.Migration1To2::class),
        AutoMigration(from = 2, to = 3),
        AutoMigration(from = 3, to = 4, spec = FieldTickDatabase.Migration3To4::class),
        AutoMigration(from = 4, to = 5),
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

    companion object {
        const val VERSION = 5
        const val NAME = "fieldtick.db"

        /** Manual migrations, in order (v1 → v2 → v3 → v4 are [AutoMigration]s, so none yet). */
        val MIGRATIONS: Array<Migration> = emptyArray()

        /** Builds the on-disk database (WAL). Call once per process; see [app.fieldtick.data.FieldTickData]. */
        fun build(context: Context, name: String = NAME): FieldTickDatabase =
            Room.databaseBuilder(context.applicationContext, FieldTickDatabase::class.java, name)
                .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                .addMigrations(*MIGRATIONS)
                .build()

        /** In-memory database for tests/previews. */
        fun inMemory(context: Context): FieldTickDatabase =
            Room.inMemoryDatabaseBuilder(context.applicationContext, FieldTickDatabase::class.java)
                .allowMainThreadQueries()
                .build()
    }
}
