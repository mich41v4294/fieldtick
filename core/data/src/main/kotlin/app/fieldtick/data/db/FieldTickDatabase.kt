package app.fieldtick.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration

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
 */
@Database(
    entities = [Session::class, SamplePoint::class, SessionEvent::class, Find::class, RockMeasurement::class, SpectrumSnapshot::class],
    version = FieldTickDatabase.VERSION,
    exportSchema = true,
)
@TypeConverters(Converters::class)
abstract class FieldTickDatabase : RoomDatabase() {
    abstract fun sessionDao(): SessionDao
    abstract fun sampleDao(): SampleDao
    abstract fun eventDao(): EventDao
    abstract fun findDao(): FindDao
    abstract fun rockDao(): RockDao
    abstract fun spectrumDao(): SpectrumDao

    companion object {
        const val VERSION = 1
        const val NAME = "fieldtick.db"

        /** Manual migrations, in order. Empty at v1. */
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
