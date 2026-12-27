package app.fieldtick.readme.detectors

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Gradle's `exportMergedManifests` writes build/docs-input/manifests/<variant>/<module>.xml. */
private const val INPUT_DIR = "build/docs-input/manifests"
private const val RATIONALE = "docs/permissions.rationale.json"
private val VARIANTS = listOf("default", "play")
private val MODULES = listOf("app", "wear")
private val PERMISSION = Regex("""<uses-permission(?:-sdk-23)?\s[^>]*?android:name="([^"]+)"""")

/**
 * docs/PERMISSIONS.md: every permission in the merged release manifests of the phone and the watch,
 * for the default (sideload) build and the Google Play build (`-Pfieldtick.playBuild=true`), with the
 * hand-written reason from docs/permissions.rationale.json. A permission without a reason fails the check,
 * so nothing reaches the manifest unexplained (also a Play review aid). Needs the exported manifests,
 * so it only runs with `-Pdocs.full` (CI).
 */
internal object PermissionsSection : Section {
    override val id = "permissions"
    override val files = listOf("docs/PERMISSIONS.md")
    override val needsFull = true

    override fun render(ctx: DocsContext): String {
        val declared = linkedMapOf<String, MutableSet<String>>() // permission -> "module/variant"
        for (variant in VARIANTS) for (module in MODULES) {
            val f = ctx.file("$INPUT_DIR/$variant/$module.xml")
            require(f.isFile) { "Missing $INPUT_DIR/$variant/$module.xml; run ./gradlew exportMergedManifests (and again with -Pfieldtick.playBuild=true -Pdocs.manifestVariant=play)" }
            PERMISSION.findAll(f.readText()).forEach { declared.getOrPut(it.groupValues[1]) { sortedSetOf() }.add("$module/$variant") }
        }
        val rationale = Json.parseToJsonElement(ctx.text(RATIONALE)).jsonObject
        val missing = declared.keys.filter { it !in rationale }
        require(missing.isEmpty()) { "Permissions without a reason in $RATIONALE: $missing" }
        val unused = rationale.keys.filter { it !in declared }
        require(unused.isEmpty()) { "Reasons in $RATIONALE for permissions no manifest declares any more: $unused" }
        fun mark(p: String, key: String) = if (key in declared.getValue(p)) "yes" else "-"
        return buildString {
            append("Generated from the merged release manifests (including library manifests) and `$RATIONALE`; ")
            append("do not edit by hand. \"Default\" is the sideload build, \"Play\" the Google Play build ")
            append("(`-Pfieldtick.playBuild=true`).\n\n")
            append("| Permission | Phone default | Phone Play | Watch default | Watch Play | Why |\n|---|---|---|---|---|---|\n")
            for (p in declared.keys.sorted()) {
                val why = rationale.getValue(p).jsonPrimitive.content.replace("|", "\\|")
                append("| `${p.removePrefix("android.permission.")}` | ${mark(p, "app/default")} | ${mark(p, "app/play")} | ")
                append("${mark(p, "wear/default")} | ${mark(p, "wear/play")} | $why |\n")
            }
        }
    }
}
