package app.fieldtick.ui.records

import app.fieldtick.data.db.FindVisibility
import app.fieldtick.data.db.visibility
import android.content.Context
import app.fieldtick.R
import app.fieldtick.data.storage.FileStore
import app.fieldtick.export.TripFormat
import app.fieldtick.export.TripWriter
import app.fieldtick.importer.trip.TripBuildOptions
import app.fieldtick.importer.trip.TripBuilder
import app.fieldtick.importer.trip.TripGroup
import app.fieldtick.importer.trip.TripPhotoProcessor
import app.fieldtick.importer.trip.TripPhotoSource
import app.fieldtick.importer.trip.TripSource
import app.fieldtick.importer.trip.TripTrim
import app.fieldtick.importer.trip.TripVoiceSource
import app.fieldtick.model.coroutines.runCatchingCancellable
import app.fieldtick.sessions.model.ExportTarget
import app.fieldtick.sessions.model.TripShareOptions
import app.fieldtick.sessions.model.TrimWalk
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.time.ZoneId

/**
 * Builds one `.fieldtick` trip file from the chosen sessions (see `docs/IMPORT_FORMATS.md`) and turns it into the
 * share / save effect. Reads through the [RecordsStore]; photos are downscaled and stripped of their metadata,
 * positions are rounded when asked, and the file never contains a device serial.
 */
internal class TripExportJob(
    private val store: RecordsStore,
    private val files: FileStore,
    private val dispatchers: RecordsDispatchers,
    private val zone: ZoneId,
    private val clock: () -> Long,
    private val untitled: (Long) -> String,
    private val appVersion: String,
    /** Other members' tracks and finds of a group outing (used when [TripShareOptions.includeGroup]). */
    private val group: GroupRecordsSource = NoGroupRecords,
) {
    suspend fun export(ids: List<Long>, options: TripShareOptions): RecordsEffect {
        val sources = ArrayList<TripSource>()
        // The user's own finds a trim left out: the group's copy of them (a Group or Shareable find) must not bring them back.
        val trimmedAwayFinds = HashSet<String>()
        // The time span kept of the user's own walks: friends' tracks of the outing are clipped to it (they started together).
        var clipFrom = Long.MAX_VALUE
        var clipTo = Long.MIN_VALUE
        var anyTrimmed = false
        for (id in ids.distinct()) {
            val session = store.observeSession(id).first() ?: continue
            val samples = withContext(dispatchers.io) { store.samples(id) }
            // "Trim start and end": each walk loses the part near where it started and ended, with the finds made there (and so
            // their photos, spectra and voice notes). Nothing is ever trimmed away entirely: the share is refused instead.
            val window = TripTrim.window(samples, options.trim, id)
            if (window.blocked) return RecordsEffect.Message(R.string.rec_export_trim_all)
            val kept = TripTrim.keep(samples, window)
            if (window.trimmed) anyTrimmed = true
            kept.firstOrNull()?.let { clipFrom = minOf(clipFrom, kept.minOf { s -> s.wallMs }) }
            kept.lastOrNull()?.let { clipTo = maxOf(clipTo, kept.maxOf { s -> s.wallMs }) }
            val (inWindow, cut) = store.observeSessionFinds(id).first().partition { window.keeps(it.find.wallMs) }
            cut.mapTo(trimmedAwayFinds) { it.find.uuid.lowercase() }
            val finds = inWindow
                // Finds set to Private (only me) stay out unless the user ticked "Include private finds". Rounded positions are
                // for wider sharing (a public destination): then only Shareable finds go in, unless that switch is on
                // (my own finds follow their own visibility, GROUP_MODE.md section 15.1).
                .filter { f ->
                    options.includePrivateFinds ||
                        if (options.roundMeters > 0) f.find.visibility == FindVisibility.PUBLIC else f.find.visibility != FindVisibility.PRIVATE
                }
                .map { RecordsViewModel.withRockScore(it) }
            val spectra = if (options.includeSpectra) {
                finds.mapNotNull { it.find.spectrumId }.distinct().mapNotNull { sid -> store.spectrum(sid)?.let { sid to it } }.toMap()
            } else {
                emptyMap()
            }
            val voice = if (options.includeVoiceNotes && options.roundMeters <= 0) {
                finds.associate { it.find.id to store.voiceNotes(it.find.id) }.filterValues { it.isNotEmpty() }
            } else {
                emptyMap()
            }
            sources += TripSource(
                session, kept, finds, spectra, voice,
                trimmed = if (window.trimmed) TripTrim.keptStats(session, samples, kept) else null,
            )
        }
        if (sources.isEmpty()) return RecordsEffect.Message(R.string.rec_export_no_gps)
        val title = options.title.trim().ifEmpty { SessionExportJob.title(sources.first().session, untitled) }
        val built = TripBuilder.build(
            sources,
            TripBuildOptions(
                title = title,
                author = options.author,
                includePhotos = options.includePhotos,
                includeSpectra = options.includeSpectra,
                includeVoiceNotes = options.includeVoiceNotes,
                roundMeters = options.roundMeters,
                appVersion = appVersion,
                createdAtMs = clock(),
            ),
            TripPhotoSource { name -> if (FileStore.isSafeName(name)) TripPhotoProcessor.prepare(files.photoFile(name)) else null },
            TripVoiceSource { name -> if (FileStore.isSafeName(name)) files.voiceNoteFile(name).takeIf { it.isFile }?.readBytes() else null },
            // The saved areas these walks were made in (an optional section of the file; a friend can add them to their map).
            areas = if (options.includeAreas) TripBuilder.areasUsedBy(runCatchingCancellable { store.surveyAreas() }.getOrDefault(emptyList()), sources) else emptyList(),
        )
        // Exact positions are for friends: everyone of the outing is included, by display name only. Rounded positions are
        // "for wider sharing", a public destination: only members who allowed it, and only the finds they marked Public.
        var content = built
        if (options.includeGroup) {
            for (outingId in sources.mapNotNull { it.session.groupOutingId }.distinct()) {
                val export = group.tripExport(outingId) ?: continue
                content = TripGroup.extend(
                    content, GroupShare.tripForDestination(export, publicOnly = options.roundMeters > 0), options.roundMeters.coerceAtLeast(0), options.trim.spec,
                    excludeFindUuids = trimmedAwayFinds,
                    clip = if (anyTrimmed && clipFrom <= clipTo) app.fieldtick.export.KeptRange(clipFrom, clipTo) else null,
                )
            }
        }
        val start = sources.minOf { it.session.startWallMs }
        val file = withContext(dispatchers.io) {
            files.newExportFile(RecordsExports.tripFileName(title, options.customTitle, start, TripFormat.EXTENSION, options.roundMeters, zone)).also { f ->
                f.outputStream().buffered().use { TripWriter.write(content, it) }
            }
        }
        return when (options.target) {
            ExportTarget.SHARE -> RecordsEffect.ShareFile(file, TripFormat.MIME, subject = title)
            // Declared as octet-stream so the storage provider keeps the .fieldtick extension (like .rctrk).
            ExportTarget.SAVE -> RecordsEffect.SaveFile(file, "application/octet-stream")
        }
    }
}

/** The author name last typed in the "Share trip" sheet, remembered on this device only. */
internal object TripSharePrefs {
    private const val FILE = "trip_share"
    private const val AUTHOR = "author"

    fun author(context: Context): String =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(AUTHOR, "").orEmpty()

    fun saveAuthor(context: Context, author: String) {
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(AUTHOR, author.trim().take(80)).apply()
    }

    fun appVersion(context: Context): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    }.getOrDefault("")
}

/**
 * Loads walks for the "Trim start and end" slider and map ([TrimWalk]): the stored samples sorted by time, the user's finds'
 * times and the stored totals. Read only; nothing is changed.
 */
internal class TrimWalks(
    private val store: RecordsStore,
    private val dispatchers: RecordsDispatchers,
    private val untitled: (Long) -> String,
) {
    suspend fun load(ids: List<Long>): List<TrimWalk> = ids.distinct().mapNotNull { id ->
        val session = store.observeSession(id).first() ?: return@mapNotNull null
        val samples = withContext(dispatchers.io) { store.samples(id) }
        val finds = store.observeSessionFinds(id).first().map { it.find.wallMs }
        withContext(dispatchers.compute) { of(session, SessionExportJob.title(session, untitled), samples, finds) }
    }

    companion object {
        fun of(session: app.fieldtick.data.db.Session, title: String, samples: List<app.fieldtick.data.db.SamplePoint>, findTimes: List<Long>): TrimWalk {
            val s = samples.sortedBy { it.wallMs }
            return TrimWalk(
                sessionId = session.id,
                title = title,
                wallMs = LongArray(s.size) { s[it].wallMs },
                lat = DoubleArray(s.size) { s[it].lat ?: Double.NaN },
                lon = DoubleArray(s.size) { s[it].lon ?: Double.NaN },
                accuracyM = DoubleArray(s.size) { s[it].accuracyM?.toDouble() ?: Double.NaN },
                doseRate = DoubleArray(s.size) { s[it].doseRateMicroSvH },
                cps = DoubleArray(s.size) { s[it].cps },
                findTimes = findTimes.toLongArray(),
                storedDoseMicroSv = session.sessionDoseMicroSv,
                storedDistanceM = session.distanceM,
            )
        }
    }
}
