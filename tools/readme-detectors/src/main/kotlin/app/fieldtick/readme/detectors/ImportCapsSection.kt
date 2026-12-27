package app.fieldtick.readme.detectors

private const val SAFE_INGESTION = "feature/importer/src/main/kotlin/app/fieldtick/importer/SafeIngestion.kt"
private const val GPX_READER = "core/export/src/main/kotlin/app/fieldtick/export/GpxReader.kt"
private const val LAYER_LOADER = "app/src/main/kotlin/app/fieldtick/ui/map/CustomLayerLoader.kt"

/** The constants behind the import size limits, read from the sources that enforce them. */
internal data class ImportLimits(
    val backupZip: Long,
    val backupUncompressed: Long,
    val trip: Long,
    val tripUncompressed: Long,
    val jsonConfig: Long,
    val jsonTrack: Long,
    val tsvTrack: Long,
    val spectrumXml: Long,
    val gpx: Long,
    val image: Long,
    val unknown: Long,
    val maxZipEntries: Long,
    val maxDrawnPoints: Long,
)

internal fun readImportLimits(ctx: DocsContext): ImportLimits {
    val ingestion = ctx.text(SAFE_INGESTION)
    fun cap(name: String) = KotlinConsts.read(ingestion, name, SAFE_INGESTION)
    val gpx = cap("GPX_BYTES")
    val readerGpx = KotlinConsts.read(ctx.text(GPX_READER), "DEFAULT_MAX_BYTES", GPX_READER)
    // The importer cap and the reader's own limit must stay equal, otherwise one rejects what the other accepts.
    require(gpx == readerGpx) { "ImportSizeCaps.GPX_BYTES ($gpx) differs from GpxReader.DEFAULT_MAX_BYTES ($readerGpx)" }
    return ImportLimits(
        backupZip = cap("BACKUP_ZIP_BYTES"),
        backupUncompressed = cap("BACKUP_UNCOMPRESSED_BYTES"),
        trip = cap("TRIP_BYTES"),
        tripUncompressed = cap("TRIP_UNCOMPRESSED_BYTES"),
        jsonConfig = cap("JSON_CONFIG_BYTES"),
        jsonTrack = cap("JSON_TRACK_BYTES"),
        tsvTrack = cap("TSV_TRACK_BYTES"),
        spectrumXml = cap("XML_SPECTRUM_BYTES"),
        gpx = gpx,
        image = cap("IMAGE_BYTES"),
        unknown = cap("UNKNOWN_BYTES"),
        maxZipEntries = cap("MAX_ZIP_ENTRIES"),
        maxDrawnPoints = KotlinConsts.read(ctx.text(LAYER_LOADER), "MAX_DRAWN_POINTS", LAYER_LOADER),
    )
}

private fun Long.grouped(): String = "%,d".format(java.util.Locale.ROOT, this)

/** Size-limit table of docs/IMPORT_FORMATS.md. */
internal object ImportCapsSection : Section {
    override val id = "import-size-caps"
    override val files = listOf("docs/IMPORT_FORMATS.md")
    override fun render(ctx: DocsContext): String {
        val l = readImportLimits(ctx)
        fun b(v: Long) = KotlinConsts.bytes(v)
        return buildString {
            append("Generated from `ImportSizeCaps` (`feature/importer`) and `GpxReader`; do not edit by hand. ")
            append("Run `./gradlew generateDocs` after changing a cap.\n\n")
            append("| Content | Size cap |\n|---|---|\n")
            append("| FieldTick backup ZIP | ${b(l.backupZip)} (${b(l.backupUncompressed)} uncompressed inspection cap, at most ${l.maxZipEntries.grouped()} entries) |\n")
            append("| FieldTick trip file (`.fieldtick`) | ${b(l.trip)} (${b(l.tripUncompressed)} uncompressed, at most ${l.maxZipEntries.grouped()} entries) |\n")
            append("| Settings, detector settings and detector config JSON | ${b(l.jsonConfig)} |\n")
            append("| RadiaCode track, TSV; Safecast bGeigie log | ${b(l.tsvTrack)} |\n")
            append("| RadiaCode track, iOS JSON | ${b(l.jsonTrack)} |\n")
            append("| GPX 1.1 / OSMAND map layer | ${b(l.gpx)} (${l.gpx.grouped()} bytes) |\n")
            append("| Gamma spectrum XML (RadiaCode / BecqMoni, ANSI N42.42) | ${b(l.spectrumXml)} |\n")
            append("| Images | ${b(l.image)} |\n")
            append("| Anything else (rejected after sniffing) | ${b(l.unknown)} |\n")
        }
    }
}

/** `100,000` etc. inside prose of docs/IMPORT_FORMATS.md. */
internal object MaxDrawnPointsSection : Section {
    override val id = "import-max-drawn-points"
    override val files = listOf("docs/IMPORT_FORMATS.md")
    override val inline = true
    override fun render(ctx: DocsContext) = readImportLimits(ctx).maxDrawnPoints.grouped()
}
