package app.fieldtick.readme.detectors

import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Licence data of the resolved dependency graph, produced by cashapp/licensee (`licenseeAndroidRelease`, see the
 * root build file) and shared by every consumer: the in-app Settings > About list (assets/licenses/libraries.tsv),
 * NOTICE and third_party_licenses/README.md. Hand-written, non-dependency credits (data sources, ported code,
 * protocol references) are NOT here; they stay in NOTICE and feature/settings CuratedNotices.kt.
 */
@Serializable
internal data class LicenseeLicense(val identifier: String? = null, val name: String? = null, val url: String? = null)

@Serializable
internal data class LicenseeScm(val url: String? = null)

@Serializable
internal data class LicenseeArtifact(
    val groupId: String,
    val artifactId: String,
    val version: String,
    val name: String? = null,
    val spdxLicenses: List<LicenseeLicense> = emptyList(),
    val unknownLicenses: List<LicenseeLicense> = emptyList(),
    val scm: LicenseeScm? = null,
) {
    val key: String get() = "$groupId:$artifactId"
}

private val LENIENT = Json { ignoreUnknownKeys = true }

internal fun parseLicenseeArtifacts(json: String): List<LicenseeArtifact> = LENIENT.decodeFromString(json)

internal fun licenceLabel(a: LicenseeArtifact): String {
    val all = a.spdxLicenses.mapNotNull { it.identifier } + a.unknownLicenses.mapNotNull { it.name }
    require(all.isNotEmpty()) { "${a.key}: no licence in the licensee report" }
    return all.distinct().sorted().joinToString(" / ") { if (it == "Android Software Development Kit License") "Android SDK License" else it }
}

/** Display names for artifacts whose POM name is unhelpful. */
private val NAME_OVERRIDES = mapOf(
    "com.github.mik3y:usb-serial-for-android" to "usb-serial-for-android",
)

private class Family(val prefix: (LicenseeArtifact) -> Boolean, val name: String, val url: String)

/** Readable groups for transitive artifacts; everything else is listed on its own. Order matters (first match). */
private val FAMILIES = listOf(
    Family({ it.groupId.startsWith("androidx.") }, "AndroidX libraries", "https://developer.android.com/jetpack"),
    Family({ it.groupId == "org.jetbrains" || it.groupId.startsWith("org.jetbrains.kotlin") }, "Kotlin, kotlinx and JetBrains annotations", "https://kotlinlang.org"),
    Family({ it.groupId == "io.netty" }, "Netty", "https://netty.io"),
    Family({ it.groupId == "com.squareup.okio" }, "Okio", "https://github.com/square/okio"),
    Family({ it.groupId == "com.squareup.okhttp3" }, "OkHttp", "https://github.com/square/okhttp"),
    Family({ it.groupId == "org.maplibre.gl" }, "MapLibre Android", "https://github.com/maplibre/maplibre-native"),
    Family({ it.groupId == "com.google.android.gms" }, "Google Play services", "https://developer.android.com/studio/terms"),
)

/** One row of the About screen / NOTICE / README: a family or single artifact in one licence. */
internal data class LicenceEntry(val name: String, val licence: String, val url: String, val artifacts: List<LicenseeArtifact>) {
    val detail: String get() = if (artifacts.size == 1) artifacts.single().let { "${it.key}:${it.version}" } else ""
}

private fun normaliseUrl(raw: String): String {
    var u = raw.trim()
    if (u.startsWith("git@github.com:")) u = "https://github.com/" + u.removePrefix("git@github.com:")
    u = u.replace("git://", "https://").replace("http://", "https://").removeSuffix(".git")
    return u
}

private fun singleUrl(a: LicenseeArtifact): String =
    a.scm?.url?.let(::normaliseUrl)?.takeIf { it.startsWith("https://") }
        ?: a.spdxLicenses.firstNotNullOfOrNull { it.url } ?: a.unknownLicenses.firstNotNullOfOrNull { it.url }
        ?: "https://mvnrepository.com/artifact/${a.groupId}/${a.artifactId}"

/** Groups [artifacts] (any order, one entry per group:artifact expected) into readable, sorted entries. */
internal fun groupEntries(artifacts: Collection<LicenseeArtifact>): List<LicenceEntry> {
    val byFamily = artifacts.groupBy { a -> FAMILIES.firstOrNull { it.prefix(a) } }
    val entries = mutableListOf<LicenceEntry>()
    for ((family, members) in byFamily) {
        if (family == null) {
            members.forEach { a ->
                entries += LicenceEntry(NAME_OVERRIDES[a.key] ?: a.name?.takeIf { it.isNotBlank() } ?: a.artifactId, licenceLabel(a), singleUrl(a), listOf(a))
            }
        } else {
            val byLicence = members.groupBy(::licenceLabel)
            for ((licence, group) in byLicence) {
                val name = if (byLicence.size > 1) "${family.name} ($licence)" else family.name
                entries += LicenceEntry(name, licence, family.url, group.sortedBy { it.key })
            }
        }
    }
    val dup = entries.groupBy { it.name }.filter { it.value.size > 1 }.keys
    require(dup.isEmpty()) { "Duplicate licence entry names (give the artifacts distinct names): $dup" }
    return entries.sortedWith(compareBy({ it.name.lowercase() }, { it.name }))
}

/** Tab-separated asset read by the About screen: name, licence, url, artifact count, detail (single artifact). */
internal fun renderLibrariesTsv(entries: List<LicenceEntry>): String =
    entries.joinToString("") { e ->
        listOf(e.name, e.licence, e.url, e.artifacts.size.toString(), e.detail).joinToString("\t") { it.replace(Regex("[\t\r\n]"), " ") } + "\n"
    }

/** The four build configurations: Play or sideload, with or without Drive sync. */
internal enum class LicenceConfig(val id: String, val label: String) {
    SIDELOAD("sideload", "Default (sideload)"),
    PLAY("play", "Google Play (`-Pfieldtick.playBuild=true`)"),
    SIDELOAD_DRIVE("sideload-drive", "Drive sync (`-Pfieldtick.driveSync=true`)"),
    PLAY_DRIVE("play-drive", "Google Play with Drive sync (`-Pfieldtick.playBuild=true -Pfieldtick.driveSync=true`)"),
    ;

    val play get() = this == PLAY || this == PLAY_DRIVE
    val drive get() = this == SIDELOAD_DRIVE || this == PLAY_DRIVE
}

/** Modules whose runtime dependencies end up in an installed APK. `face` is resource-only (hasCode=false). */
internal val SHIPPED_MODULES = listOf("app", "wear")
internal const val FACE_MODULE = "wear-watchface"
private const val LICENSEE_INPUT = "build/docs-input/licensee"

internal class LicenceInventory(private val byConfig: Map<LicenceConfig, Map<String, List<LicenseeArtifact>>>) {
    fun modules(config: LicenceConfig): Map<String, List<LicenseeArtifact>> = byConfig.getValue(config)

    /** Artifacts shipped in [config] (phone + watch), one per group:artifact (highest version wins). */
    fun shipped(config: LicenceConfig): List<LicenseeArtifact> =
        SHIPPED_MODULES.flatMap { modules(config).getValue(it) }
            .groupBy { it.key }
            .map { (_, v) -> v.maxWith { a, b -> LONG_VERSION.compare(versionKey(a.version), versionKey(b.version)) } }
            .sortedBy { it.key }

    /** Modules (app / wear) that contain any artifact of [entry] in [config]. */
    fun where(config: LicenceConfig, entry: LicenceEntry): List<String> {
        val keys = entry.artifacts.map { it.key }.toSet()
        return SHIPPED_MODULES.filter { m -> modules(config).getValue(m).any { it.key in keys } }
    }

    /** Artifacts present in every configuration. */
    fun common(): List<LicenseeArtifact> {
        val all = LicenceConfig.entries
        return shipped(LicenceConfig.SIDELOAD).filter { a -> all.all { c -> shipped(c).any { it.key == a.key } } }
    }

    /** Artifacts only in the sideload builds (not Play); none at present. Fails on any other presence pattern. */
    fun sideloadOnly(): List<LicenseeArtifact> = only("sideload-only")
    /** Artifacts only in Drive-sync builds: AppAuth. */
    fun driveOnly(): List<LicenseeArtifact> = only("drive-only")

    private fun only(what: String): List<LicenseeArtifact> {
        val result = mutableListOf<LicenseeArtifact>()
        val commonKeys = common().map { it.key }.toSet()
        val keys = LicenceConfig.entries.flatMap { c -> shipped(c).map { it.key } }.toSet() - commonKeys
        for (key in keys.sorted()) {
            val present = LicenceConfig.entries.filter { c -> shipped(c).any { it.key == key } }.toSet()
            val kind = when (present) {
                setOf(LicenceConfig.SIDELOAD, LicenceConfig.SIDELOAD_DRIVE) -> "sideload-only"
                setOf(LicenceConfig.SIDELOAD_DRIVE, LicenceConfig.PLAY_DRIVE) -> "drive-only"
                else -> error("Dependency $key is present only in $present: NOTICE supports only \"all builds\", \"sideload only\" and \"Drive sync only\"; extend the generator and copyLicenceTexts")
            }
            if (kind == what) result += shipped(present.first()).first { it.key == key }
        }
        return result
    }

    companion object {
        fun load(ctx: DocsContext): LicenceInventory {
            val data = LicenceConfig.entries.associateWith { config ->
                (SHIPPED_MODULES + FACE_MODULE).associateWith { module ->
                    val f = ctx.file("$LICENSEE_INPUT/${config.id}/$module.json")
                    require(f.isFile) {
                        "Missing $LICENSEE_INPUT/${config.id}/$module.json; run ./gradlew exportLicensee once per build configuration " +
                            "(default, -Pfieldtick.playBuild=true, -Pfieldtick.driveSync=true, both); see CONTRIBUTING.md"
                    }
                    parseLicenseeArtifacts(f.readText())
                }
            }
            return LicenceInventory(data)
        }

        private fun versionKey(v: String): List<Long> = v.split('.', '-').map { it.toLongOrNull() ?: 0L }
    }
}

private val LONG_VERSION = Comparator<List<Long>> { a, b ->
    for (i in 0 until maxOf(a.size, b.size)) {
        val c = (a.getOrElse(i) { 0 }).compareTo(b.getOrElse(i) { 0 })
        if (c != 0) return@Comparator c
    }
    0
}

/** Lists a library family compactly: the artifacts when few, otherwise the Maven groups. */
private fun members(e: LicenceEntry): String = when {
    e.artifacts.size == 1 -> e.detail
    e.artifacts.size <= 5 -> e.artifacts.joinToString(", ") { "${it.key}:${it.version}" }
    else -> "${e.artifacts.size} artifacts"
}

private fun noticeLines(entries: List<LicenceEntry>): String = entries.joinToString("\n") { e ->
    "- ${e.name} — ${e.licence} — ${e.url}\n  ${members(e)}"
}

/**
 * NOTICE: libraries resolved into the shipped apps, for all builds, then the sideload-only and Drive-sync-only blocks
 * that copyLicenceTexts keeps or drops per build (same `[... builds only]` marker lines as the hand-written parts).
 */
internal object LicencesNoticeSection : Section {
    override val id = "third-party-libraries"
    override val files = listOf("NOTICE")
    override val needsFull = true

    override fun render(ctx: DocsContext): String {
        val inv = LicenceInventory.load(ctx)
        return buildString {
            append("Libraries packaged in the apps (generated from the resolved dependency graph by licensee; do not edit.\n")
            append("The phone app contains all of them, the watch app a subset):\n\n")
            append(noticeLines(groupEntries(inv.common())))
            val sideload = inv.sideloadOnly()
            if (sideload.isNotEmpty()) append("\n[Sideload builds only]\n${noticeLines(groupEntries(sideload))}\n[End of sideload-only text]")
            val drive = inv.driveOnly()
            if (drive.isNotEmpty()) append("\n[Drive sync builds only]\n${noticeLines(groupEntries(drive))}\n[End of Drive-sync-only text]")
        }
    }
}

/** third_party_licenses/README.md: the per-configuration inventories. */
internal object LicencesReadmeSection : Section {
    override val id = "dependency-licences"
    override val files = listOf("third_party_licenses/README.md")
    override val needsFull = true

    override fun render(ctx: DocsContext): String {
        val inv = LicenceInventory.load(ctx)
        return buildString {
            append("Generated by `./gradlew generateDocs -Pdocs.full` from the cashapp/licensee reports of `:app`, `:wear` and ")
            append("`:wear-watchface` (resolved runtime dependencies, one run per build configuration); do not edit by hand. ")
            append("Only the licences allowed in the root `build.gradle.kts` (Apache-2.0, MIT, MIT-0, BSD-2-Clause, BSD-3-Clause, ")
            append("plus the explicit Google Play services allowance) pass the build.\n")
            for (config in LicenceConfig.entries) {
                val entries = groupEntries(inv.shipped(config))
                val face = inv.modules(config).getValue(FACE_MODULE)
                append("\n### ${config.label}\n\n")
                append("${entries.sumOf { it.artifacts.size }} libraries in ${entries.size} entries. The watch faces (`:wear-watchface`) are resource-only ")
                append("(no code): the audit passes, nothing is packaged (${face.size} build-classpath entries, none shipped).\n\n")
                append("| Component | Licence | Artifacts | In |\n|---|---|---|---|\n")
                for (e in entries) {
                    val where = inv.where(config, e).joinToString(" + ") { if (it == "app") "phone" else "watch" }
                    append("| ${e.name.replace("|", "\\|")} | ${e.licence} | ${e.artifacts.size} | $where |\n")
                }
            }
        }
    }
}

/** Entry point used by the `:app` Gradle task that writes assets/licenses/libraries.tsv for the variant being built. */
object LicenceAssetMain {
    @JvmStatic
    fun main(args: Array<String>) {
        require(args.size >= 2) { "usage: LicenceAssetMain <out.tsv> <artifacts.json>" }
        val artifacts = parseLicenseeArtifacts(File(args[1]).readText())
        File(args[0]).apply { parentFile.mkdirs() }.writeText(renderLibrariesTsv(groupEntries(artifacts)))
    }
}
