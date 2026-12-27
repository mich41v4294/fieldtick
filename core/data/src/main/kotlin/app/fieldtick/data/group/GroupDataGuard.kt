package app.fieldtick.data.group

import android.content.Context
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import app.fieldtick.group.GroupStore
import app.fieldtick.data.OutingArchiveJson
import app.fieldtick.model.board.ArchiveKeys
import app.fieldtick.model.board.OutingArchive
import java.io.File
import java.security.KeyStore

/** Android Keystore aliases of group mode (all deleted on restore / identity loss). */
object GroupKeyAliases {
    const val SIGN = "fieldtick.group.sign"
    const val AGREE = "fieldtick.group.agree"

    /** AES key that encrypts the symmetric key files of [GroupKeyFiles] and the software-fallback identity. */
    const val FILE_CIPHER = "fieldtick_group_keys_v1"
}

/** Where group files live: all under `noBackupFilesDir`, so cloud backup and device transfer skip them. */
class GroupDirs(noBackupDir: File) {
    val keysDir = File(noBackupDir, "group-keys")
    val blobsDir = File(noBackupDir, "group-blobs")

    /** Software-fallback identity (only used when the Keystore refuses the key types). */
    val identityDir = File(noBackupDir, "group-identity")

    /**
     * Details (polygons, proposer) of the group's sweep proposals the user declined (`PrefsProposalMemory` in the app writes it,
     * GROUP_MODE.md 15.3). Group data: it goes with the identity, on restore and when the identity is lost.
     */
    val declinedProposalsFile = File(noBackupDir, DECLINED_PROPOSALS_FILE)

    fun deleteAll() {
        keysDir.deleteRecursively(); blobsDir.deleteRecursively(); identityDir.deleteRecursively()
        declinedProposalsFile.delete(); File(declinedProposalsFile.path + ".tmp").delete()
    }

    constructor(context: Context) : this(context.noBackupFilesDir)

    companion object {
        const val DECLINED_PROPOSALS_FILE = "sweep_declined_proposals.bin"
    }
}

/** Deletes this install's group identity (key pairs and the key-file cipher). A new identity is created lazily afterwards. */
fun interface GroupIdentityWiper {
    fun wipeIdentity()

    companion object {
        val None = GroupIdentityWiper {}
    }
}

/** Production wiper: Keystore aliases plus every group file. Never throws. */
class AndroidGroupIdentityWiper(private val dirs: GroupDirs) : GroupIdentityWiper {
    constructor(context: Context) : this(GroupDirs(context))

    override fun wipeIdentity() {
        runCatching {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            for (alias in listOf(GroupKeyAliases.SIGN, GroupKeyAliases.AGREE, GroupKeyAliases.FILE_CIPHER)) runCatching { ks.deleteEntry(alias) }
        }.onFailure { Log.w(TAG, "Keystore not available while wiping the group identity", it) }
        dirs.deleteAll()
    }

    private companion object { const val TAG = "GroupDataGuard" }
}

/**
 * Keeps group data out of backups and keeps a restored or damaged install from reusing sequence numbers
 * (docs/design/GROUP_MODE.md section 2.5).
 */
object GroupDataGuard {
    /** Every table of group mode. Backups clear all of them; none may ever be listed in a backup manifest. */
    val GROUP_TABLES: List<String> = listOf(
        "group_groups", "group_members", "group_outings", "group_events", "group_seq", "group_equivocations",
        "group_track_points", "group_finds", "group_coverage", "group_sweep", "group_blobs", "group_meta", "group_seed", "group_kv",
    )

    /**
     * Tables outside the `group_*` set that hold only other members' data: `coverage_remote_cells` keeps the cells friends
     * covered (raw member ids, positions of a few metres). Cleared with the group tables.
     */
    val FRIEND_TABLES: List<String> = listOf("coverage_remote_cells")

    /**
     * Empties every group table (and [FRIEND_TABLES]) of a database FILE (the backup's copy, the restored database or the
     * previous generation a restore keeps, never the live one), clears `sessions.groupOutingId`, replaces the outing id in the
     * origin of kept friends' finds (`group:<outingId>`) by its archive pseudonym, and vacuums so no group page remains in the
     * file. Tolerates older schemas.
     */
    fun purgeDatabaseFile(file: File) {
        // A file that is not a SQLite database is left alone (and never handed to SQLite, whose default corruption
        // handler would delete it).
        val magic = ByteArray(16)
        val ok = runCatching { file.inputStream().use { it.read(magic) == 16 } }.getOrDefault(false) &&
            String(magic, Charsets.ISO_8859_1) == "SQLite format 3\u0000"
        if (!ok) return
        val d = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE, DatabaseErrorHandler { })
        try {
            val sql = FileSql(d)
            val tables = sql.tables()
            d.beginTransaction()
            try {
                for (t in GROUP_TABLES + FRIEND_TABLES) if (t in tables) d.execSQL("DELETE FROM $t")
                if ("sessions" in tables && "groupOutingId" in sql.columns("sessions")) {
                    d.execSQL("UPDATE sessions SET groupOutingId = NULL WHERE groupOutingId IS NOT NULL")
                }
                scrubUserData(sql, tables)
                d.setTransactionSuccessful()
            } finally {
                d.endTransaction()
            }
            d.execSQL("VACUUM")
        } finally {
            d.close()
        }
    }

    /**
     * What a purge does to the user's own tables (the database file of a backup or a restore, or the live database a start-up purge
     * cleans): kept friends' finds keep their "From …" badge but their origin loses the raw outing and owner ids, saved areas stop a
     * group's sweep, and outing results keep friends' finds only as counts.
     */
    private fun scrubUserData(sql: Sql, tables: Set<String>) {
        // A friend's find the user kept is the user's own data and stays, with its "From …" badge; its origin names the
        // outing ("group:<outingId>"), which must not leave the device: the archive pseudonym takes its place.
        for (t in listOf("finds", "sessions")) if (t in tables && "originTripUuid" in sql.columns(t)) pseudonymiseGroupOrigins(sql, t)
        // Saved areas are the user's own data and stay. A sweep that belongs to a group outing does not: the outing is
        // gone from this database, so the area is kept but nothing keeps "running" for a plan nobody shares any more.
        if ("survey_areas" in tables) { val cols = sql.columns("survey_areas"); unlinkGroupSweeps({ sql.exec(it) }) { it in cols } }
        // Outing results (the leaderboards) are the user's to keep, but friends' finds in them are not theirs: the copy
        // that leaves the device keeps friends' finds only as counts (section "Data on device and backups").
        if ("outing_archives" in tables && "json" in sql.columns("outing_archives")) scrubArchives(sql)
    }

    /**
     * Fails (IllegalStateException) unless [file] is a SQLite database that holds no group or friend data: no row in a group or
     * friend table, no session linked to an outing, no kept find's origin that still names its owner, no saved area running a
     * group sweep. Run on the backup copy after [purgeDatabaseFile], so a purge that did not happen can never be zipped.
     */
    fun assertPurged(file: File) {
        val magic = ByteArray(16)
        val ok = runCatching { file.inputStream().use { it.read(magic) == 16 } }.getOrDefault(false) &&
            String(magic, Charsets.ISO_8859_1) == "SQLite format 3\u0000"
        check(ok) { "not a database" }
        val d = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY, DatabaseErrorHandler { })
        try {
            val sql = FileSql(d)
            val tables = sql.tables()
            fun none(what: String, query: String) = check(sql.strings(query).firstOrNull()?.firstOrNull() == "0") { "group data left: $what" }
            for (t in GROUP_TABLES + FRIEND_TABLES) if (t in tables) none(t, "SELECT COUNT(*) FROM $t")
            if ("sessions" in tables && "groupOutingId" in sql.columns("sessions")) none("session link", "SELECT COUNT(*) FROM sessions WHERE groupOutingId IS NOT NULL")
            for (t in listOf("finds", "sessions")) if (t in tables && "originTripUuid" in sql.columns(t)) {
                none("$t origin", "SELECT COUNT(*) FROM $t WHERE originTripUuid LIKE '$GROUP_ORIGIN%:%'")
            }
            if ("survey_areas" in tables && "groupPlanId" in sql.columns("survey_areas")) none("group sweep", "SELECT COUNT(*) FROM survey_areas WHERE groupPlanId IS NOT NULL")
        } finally {
            d.close()
        }
    }

    /** A sweep that belongs to a group plan is kept as an area but no longer "runs" for a plan nobody shares any more. */
    private fun unlinkGroupSweeps(exec: (String) -> Unit, hasColumn: (String) -> Boolean) {
        if (!hasColumn("groupPlanId")) return
        val proposer = if (hasColumn("groupProposerHex")) ", groupProposerHex = NULL" else ""
        val plan = if (hasColumn("sweepPlan")) ", sweepPlan = NULL" else ""
        exec(
            "UPDATE survey_areas SET sweepActive = 0, sweepSpacingM = NULL, sweepBearingDeg = NULL, sweepStartLat = NULL, " +
                "sweepStartLon = NULL, sweepStartedWallMs = NULL, groupPlanId = NULL$proposer$plan WHERE groupPlanId IS NOT NULL",
        )
    }

    private fun scrubArchives(sql: Sql) {
        // Keys and lengths first, the JSON in pieces: an archive can be larger than one cursor window (2 MiB).
        val rows = sql.strings("SELECT outingKey, length(json) FROM outing_archives").map { it[0].orEmpty() to (it[1]?.toIntOrNull() ?: 0) }
        for ((key, length) in rows) {
            val json = StringBuilder(length)
            var start = 1
            while (start <= length) {
                val part = sql.strings("SELECT substr(json, ?, ?) FROM outing_archives WHERE outingKey = ?", arrayOf(start.toString(), JSON_PART_CHARS.toString(), key))
                    .firstOrNull()?.firstOrNull()
                if (part.isNullOrEmpty()) break
                json.append(part); start += part.codePointCount(0, part.length)
            }
            // An archive that does not parse cannot be scrubbed: it does not go into the copy at all.
            val scrubbed = runCatching { OutingArchiveJson.encode(scrubForBackup(OutingArchiveJson.decode(json.toString()))) }.getOrNull()
            if (scrubbed == null) sql.exec("DELETE FROM outing_archives WHERE outingKey = ?", arrayOf(key))
            else sql.exec("UPDATE outing_archives SET json = ? WHERE outingKey = ?", arrayOf(scrubbed, key))
        }
    }

    /**
     * The backup form of an outing archive: friends' finds stay as entries (the "most finds" board still counts them) but lose
     * their name, position, dose rate, ratio, time (the outing's start instead) and publishable flag, friends lose their consent flag
     * and friends' tracks lose their highest dose rate. Display names, colours, distances
     * and covered ground stay (the boards need them); the user's own finds stay complete.
     */
    fun scrubForBackup(a: OutingArchive): OutingArchive {
        val mine = a.members.filter { it.isMe }.map { it.key }.toSet()
        return a.copy(
            finds = a.finds.mapIndexed { i, f ->
                if (f.memberKey in mine) f
                else f.copy(uuid = "${a.outingKey}-$i", tMs = a.startMs, latE7 = null, lonE7 = null, name = "", doseNSvH = 0, ratioMilli = null, publishable = false)
            },
            // Friends' consent to public sharing is no use without their finds' details (none of those is publishable here).
            members = a.members.map { m -> if (m.isMe) m else m.copy(allowsPublicSharing = false) },
            tracks = a.tracks.map { t -> if (t.memberKey in mine) t else t.copy(maxDoseNSvH = null) },
            viewerPrivateFinds = emptyList(),
        )
    }

    /** After "Delete friends' data from this group": the kept leaderboards no longer say where friends' finds were. */
    fun dropFriendsPositions(a: OutingArchive): OutingArchive {
        val mine = a.members.filter { it.isMe }.map { it.key }.toSet()
        return a.copy(finds = a.finds.map { f -> if (f.memberKey in mine) f else f.copy(latE7 = null, lonE7 = null) })
    }

    private fun pseudonymiseGroupOrigins(sql: Sql, table: String) {
        val origins = sql.strings("SELECT DISTINCT originTripUuid FROM $table WHERE originTripUuid LIKE 'group:%'").mapNotNull { it[0] }
        for (origin in origins) {
            // Always 32 hex characters, so readers that parse the rest as an outing id keep working (they just find no such outing).
            // A restore hashes it again; nothing links it to the archive key.
            // "group:<outingId>" or "group:<outingId>:<ownerMemberId>" (the owner is recorded since review round 1): the member id
            // is dropped altogether, the outing id becomes its pseudonym.
            val outing = origin.removePrefix(GROUP_ORIGIN).substringBefore(':').lowercase()
            val replacement = GROUP_ORIGIN + ArchiveKeys.outing(outing)
            sql.exec("UPDATE $table SET originTripUuid = ? WHERE originTripUuid = ?", arrayOf(replacement, origin))
        }
    }

    /** The few statements a purge needs, on a database file ([FileSql]) or on the live Room database ([LiveSql]). */
    private interface Sql {
        fun strings(query: String, args: Array<String> = emptyArray()): List<List<String?>>
        fun exec(statement: String, args: Array<Any?> = emptyArray())
        fun columns(table: String): Set<String>
        fun tables(): Set<String> = strings("SELECT name FROM sqlite_master WHERE type = 'table'").mapNotNull { it[0] }.toSet()
    }

    private fun rows(c: android.database.Cursor): List<List<String?>> = buildList {
        while (c.moveToNext()) add(List(c.columnCount) { if (c.isNull(it)) null else c.getString(it) })
    }

    private fun columnNames(c: android.database.Cursor): Set<String> {
        val i = c.getColumnIndex("name")
        return buildSet { while (i >= 0 && c.moveToNext()) add(c.getString(i)) }
    }

    private class FileSql(private val d: SQLiteDatabase) : Sql {
        override fun strings(query: String, args: Array<String>) = d.rawQuery(query, args).use(::rows)
        override fun exec(statement: String, args: Array<Any?>) = if (args.isEmpty()) d.execSQL(statement) else d.execSQL(statement, args)
        override fun columns(table: String) = d.rawQuery("PRAGMA table_info($table)", null).use(::columnNames)
    }

    private class LiveSql(private val d: androidx.sqlite.db.SupportSQLiteDatabase) : Sql {
        override fun strings(query: String, args: Array<String>) = d.query(query, arrayOf<Any?>(*args)).use(::rows)
        override fun exec(statement: String, args: Array<Any?>) = if (args.isEmpty()) d.execSQL(statement) else d.execSQL(statement, args)
        override fun columns(table: String) = d.query("PRAGMA table_info($table)").use(::columnNames)
    }

    /**
     * After a restore was applied: purge the restored database file, delete group files and the Keystore identity,
     * so the user is a fresh member. [previousDbFile] is the replaced database the restore keeps for a manual undo: its group
     * data is purged too (nothing can use it once the identity is gone, and it would otherwise stay on the phone unseen).
     * Best effort (never fails the restore); [wipeIfIdentityLost] backs it up.
     */
    fun purgeAfterRestore(dbFile: File, dirs: GroupDirs, wiper: GroupIdentityWiper, previousDbFile: File? = null) {
        runCatching { if (dbFile.isFile) purgeDatabaseFile(dbFile) }.onFailure { Log.w(TAG, "Purging group tables of the restored database failed", it) }
        if (previousDbFile != null) {
            runCatching { if (previousDbFile.isFile) purgeDatabaseFile(previousDbFile) }.onFailure { Log.w(TAG, "Purging group tables of the previous database failed", it) }
        }
        runCatching { dirs.deleteAll() }
        runCatching { wiper.wipeIdentity() }.onFailure { Log.w(TAG, "Wiping the group identity failed", it) }
    }

    /**
     * Start-up check: when no group exists in the database but an identity (Keystore key or fallback file) does, the
     * database was cleared or replaced, and the old identity's sequence counters are gone. Delete the identity so a
     * fresh one (new member id) is generated. Returns true when a wipe happened.
     */
    suspend fun wipeIfIdentityLost(store: GroupStore, identityExists: () -> Boolean, wiper: GroupIdentityWiper): Boolean {
        if (store.groups().isNotEmpty() || !identityExists()) return false
        wiper.wipeIdentity()
        return true
    }

    /** Whether an identity exists; [UNKNOWN] when the Keystore could not be asked (then nothing is ever deleted). */
    enum class IdentityPresence { PRESENT, ABSENT, UNKNOWN }

    /** What [checkOnStart] did. */
    enum class StartCheck { NOTHING, IDENTITY_WIPED, GROUP_DATA_PURGED }

    /**
     * Start-up check, run before group mode loads the identity (asserted with [identityLoaded]; GROUP_MODE.md "Data on device and
     * backups"):
     * - group data but **no** identity (positively absent: the database came from another install, e.g. a device-to-device
     *   transfer or an old adb backup, while keys and identity never leave a phone): friends' data here can never be synced,
     *   verified or deleted from the group again, so all group and friend data is purged ([purgeGroupData]) and the remains of
     *   the identity (key-file cipher) go;
     * - an identity but no group data: the database was cleared or replaced, the identity's seq counters are gone, so the identity
     *   is deleted (a fresh member id is created later).
     * Nothing happens when the Keystore cannot be asked ([IdentityPresence.UNKNOWN]).
     */
    suspend fun checkOnStart(
        groupDataExists: suspend () -> Boolean,
        identity: () -> IdentityPresence,
        identityLoaded: () -> Boolean,
        purgeGroupData: suspend () -> Unit,
        wiper: GroupIdentityWiper,
    ): StartCheck {
        check(!identityLoaded()) { "The group data check must run before the group identity is loaded" }
        val presence = identity()
        if (presence == IdentityPresence.UNKNOWN) return StartCheck.NOTHING
        val hasData = groupDataExists()
        return when {
            hasData && presence == IdentityPresence.ABSENT -> {
                purgeGroupData()
                wiper.wipeIdentity()
                StartCheck.GROUP_DATA_PURGED
            }
            !hasData && presence == IdentityPresence.PRESENT -> { wiper.wipeIdentity(); StartCheck.IDENTITY_WIPED }
            else -> StartCheck.NOTHING
        }
    }

    /**
     * The live-database part of a purge besides [GroupStore.wipeAll] (which empties the group tables, friends' coverage cells and
     * the sessions' outing links): group sweeps of saved areas stop, and the freed pages are vacuumed so no friend's position
     * stays readable in the file.
     */
    fun purgeLiveDatabase(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        // The same as a restored database gets (a database from another install is what this purge is for): kept finds' origins,
        // saved areas' group sweeps and the outing results' friends' finds (only counted from now on).
        val sql = LiveSql(db)
        db.beginTransaction()
        try {
            scrubUserData(sql, sql.tables())
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        runCatching { db.execSQL("VACUUM") }.onFailure { Log.w(TAG, "VACUUM after the group purge failed", it) }
    }

    /** Three-state [androidIdentityExists]: a Keystore that throws is [IdentityPresence.UNKNOWN], never "absent". */
    fun androidIdentityPresence(dirs: GroupDirs): IdentityPresence {
        if (dirs.identityDir.list().orEmpty().isNotEmpty()) return IdentityPresence.PRESENT
        return try {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (ks.containsAlias(GroupKeyAliases.SIGN) || ks.containsAlias(GroupKeyAliases.AGREE)) IdentityPresence.PRESENT else IdentityPresence.ABSENT
        } catch (e: Exception) {
            Log.w(TAG, "Keystore not available for the group identity check", e)
            IdentityPresence.UNKNOWN
        }
    }

    /** True when either Keystore alias or a fallback identity file exists. */
    fun androidIdentityExists(dirs: GroupDirs): Boolean {
        if (dirs.identityDir.list().orEmpty().isNotEmpty()) return true
        return runCatching {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            ks.containsAlias(GroupKeyAliases.SIGN) || ks.containsAlias(GroupKeyAliases.AGREE)
        }.getOrDefault(false)
    }

    private const val TAG = "GroupDataGuard"
    private const val GROUP_ORIGIN = "group:"

    /** Characters per read of an archive's JSON (see [app.fieldtick.data.OutingArchiveRepository]). */
    private const val JSON_PART_CHARS = 256 * 1024
}
