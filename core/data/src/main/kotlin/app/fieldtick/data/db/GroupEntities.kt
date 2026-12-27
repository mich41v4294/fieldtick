package app.fieldtick.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/*
 * Group mode persistence (schema v13), see docs/design/GROUP_MODE.md section 7.
 *
 * Plain primitives only and deliberately no foreign keys (neither between these tables nor to `sessions`), so a
 * group can be removed with one transaction and the sessions migration stays trivial. All ids are lowercase hex text
 * (16 bytes = 32 chars). `group_events` is the source of truth; the track, find, coverage and sweep tables are
 * projections the sync engine can rebuild from it. Symmetric group keys are NOT in the database: they live in
 * `noBackupFilesDir/group-keys` ([app.fieldtick.data.group.GroupKeyFiles]).
 *
 * None of these tables may ever leave the device: the backup and restore code clears them
 * ([app.fieldtick.data.group.GroupDataGuard.GROUP_TABLES]).
 */

@Entity(tableName = "group_groups")
data class GroupRow(
    @PrimaryKey val groupId: String,
    val name: String,
    val meId: String,
    val organizerId: String,
    val controlGen: Int,
    val createdAtMs: Long,
    val dissolved: Boolean,
    @ColumnInfo(defaultValue = "0") val lastActiveMs: Long = 0,
)

@Entity(tableName = "group_members", primaryKeys = ["groupId", "memberId"])
data class GroupMemberRow(
    val groupId: String,
    val memberId: String,
    val signPub: ByteArray,
    val agreePub: ByteArray,
    val name: String,
    val colourArgb: Int,
    /** [app.fieldtick.group.Role] ordinal. */
    val role: Int,
    /** [app.fieldtick.group.MemberState] ordinal. */
    val state: Int,
    @ColumnInfo(defaultValue = "0") val joinedAtMs: Long = 0,
    val revokedCutoffJson: String? = null,
    @ColumnInfo(defaultValue = "0") val clockOffsetMs: Long = 0,
    val lastHeardMs: Long? = null,
)

@Entity(tableName = "group_outings", indices = [Index(value = ["groupId", "startMs"])])
data class GroupOutingRow(
    @PrimaryKey val outingId: String,
    val groupId: String,
    val name: String,
    val startMs: Long,
    val endMs: Long?,
    val startedBy: String,
    val gen: Int,
    /** [app.fieldtick.group.OutingState] ordinal. */
    val state: Int,
    val mySessionUuid: String? = null,
    @ColumnInfo(defaultValue = "0") val participating: Boolean = false,
)

/**
 * One envelope of a stream. [bytes] is the exact wire form, NULL once the row is compacted or rejected, so the
 * seq stays counted in the version vector without its payload. [compacted]: 0 live, 1 compacted, 2 rejected.
 * Every query goes by the key (one stream) or by group (the index); v20 dropped an index on `(groupId, type, hlcMs)` that no
 * query used and that cost about an eighth of every row, compacted ones included.
 */
@Entity(
    tableName = "group_events",
    primaryKeys = ["scope", "memberId", "seq"],
    indices = [Index(value = ["groupId", "scope", "memberId", "seq"])],
)
data class GroupEventRow(
    val groupId: String,
    val scope: String,
    val memberId: String,
    val seq: Long,
    val gen: Int,
    val type: Int,
    val hlcMs: Long,
    /** Envelope kind (0 event, 1 key material). */
    @ColumnInfo(defaultValue = "0") val kind: Int,
    val bytes: ByteArray?,
    val hash: ByteArray,
    @ColumnInfo(defaultValue = "0") val compacted: Int,
)

/** Per stream: the durable reserved seq high-water (never reuse a seq/nonce) and the compaction mark. */
@Entity(tableName = "group_seq", primaryKeys = ["scope", "memberId"])
data class GroupSeqRow(
    val scope: String,
    val memberId: String,
    @ColumnInfo(defaultValue = "0") val reserved: Long = 0,
    @ColumnInfo(defaultValue = "0") val compactedBelow: Long = 0,
)

/** The second, different envelope seen for an already used (stream, seq): evidence of equivocation. */
@Entity(
    tableName = "group_equivocations",
    primaryKeys = ["scope", "memberId", "seq", "hash"],
    indices = [Index("groupId")],
)
data class GroupEquivocationRow(
    val groupId: String,
    val scope: String,
    val memberId: String,
    val seq: Long,
    val hash: ByteArray,
    val gen: Int,
    val type: Int,
    val hlcMs: Long,
    @ColumnInfo(defaultValue = "0") val kind: Int,
    val bytes: ByteArray,
)

@Entity(
    tableName = "group_track_points",
    primaryKeys = ["outingId", "memberId", "seq"],
    indices = [Index(value = ["outingId", "memberId", "tMs"])],
)
data class GroupTrackPointRow(
    val outingId: String,
    val memberId: String,
    val seq: Long,
    val tMs: Long,
    val latE7: Int,
    val lonE7: Int,
    val accDm: Int,
    val doseNSvH: Long?,
    val cps: Long?,
)

/**
 * Per (outing, find): the same find can be shared in several outings (an explicit Group choice later, GROUP_MODE.md 15.2), and
 * each outing folds and rebuilds its own copy (schema v19; v13..v18 keyed by `findUuid` alone, so a second outing took the row).
 * The key serves the per-outing reads; the `findUuid` index (v20) serves the kept-copy lookups by uuid that every upsert makes
 * (without it each one scanned the whole table).
 */
@Entity(tableName = "group_finds", primaryKeys = ["outingId", "findUuid"], indices = [Index("findUuid")])
data class GroupFindRow(
    val findUuid: String,
    val outingId: String,
    val memberId: String,
    val tMs: Long,
    val latE7: Int?,
    val lonE7: Int?,
    val accDm: Int,
    val name: String,
    val note: String,
    val peakDoseNSvH: Long,
    val peakCps: Long,
    val ratioMilli: Int?,
    val band: Int,
    val photoBlobsJson: String,
    val deleted: Boolean,
    val savedFindId: Long?,
)

@Entity(tableName = "group_coverage", primaryKeys = ["outingId", "gridId", "cell"])
data class GroupCoverageRow(
    val outingId: String,
    val gridId: String,
    val cell: Long,
    val memberId: String,
    val firstMs: Long,
)

@Entity(tableName = "group_sweep", primaryKeys = ["outingId", "planId"])
data class GroupSweepRow(
    val outingId: String,
    val planId: String,
    val planJson: String,
    val claimsJson: String,
    val hlcMs: Long,
    val writer: String,
)

/** Photo blobs (own and fetched, files under `noBackupFilesDir/group-blobs/<group>/<blobId>`). */
@Entity(tableName = "group_blobs", indices = [Index("groupId")])
data class GroupBlobRow(
    @PrimaryKey val blobId: String,
    val groupId: String,
    val outingId: String,
    val size: Long,
    val sha256: ByteArray,
    /** 0 partial, 1 complete, 2 evicted. */
    val state: Int,
    val path: String? = null,
    /** Contiguous bytes held (resume offset). */
    @ColumnInfo(defaultValue = "0") val received: Long = 0,
    /** 1 when this phone made the photo (never evicted). */
    @ColumnInfo(defaultValue = "0") val own: Boolean = false,
    @ColumnInfo(defaultValue = "0") val lastUsedMs: Long = 0,
    /** 0 thumbnail, 1 full photo. */
    @ColumnInfo(defaultValue = "0") val kind: Int = 0,
)

/** Small per-group durable values (rekeyed departures, presence high-water, late admits). Never leaves the device. */
@Entity(tableName = "group_kv", primaryKeys = ["groupId", "key"])
data class GroupKvRow(
    val groupId: String,
    val key: String,
    val value: ByteArray,
)

/** Single row (`id = 1`): the hybrid-clock high-water. */
@Entity(tableName = "group_meta")
data class GroupMetaRow(
    @PrimaryKey val id: Int = 1,
    @ColumnInfo(defaultValue = "0") val hlc: Long = 0,
)

/** Founding roster of a group (written once; the `group_members` table is rebuilt from it plus the control events). */
@Entity(tableName = "group_seed", primaryKeys = ["groupId", "position"])
data class GroupSeedRow(
    val groupId: String,
    /** Index in the stored list (keeps the order; the store contract allows the same member id twice). */
    val position: Int,
    val memberId: String,
    val signPub: ByteArray,
    val agreePub: ByteArray,
    val name: String,
    val colourArgb: Int,
    val role: Int,
    val state: Int,
)
