package app.fieldtick.readme.detectors

import java.io.File

/**
 * README "Watch faces": one row per face flavour of `:wear-watchface` (the `create("<flavour>")` entries of its build script),
 * with the face name (`watch_face_name` of the flavour), its description (`wear-watchface/src/<flavour>/description.txt`) and
 * the framed previews `docs/screenshots/readme/watch-face-<flavour>[-alarm|-night].png` that the README composer makes from the
 * emulator captures (`docs/screenshots/emulator/watch_face_<flavour>[_alarm|_night].png`, `tools/wff-shots.sh`). Adding a
 * flavour without a description, its two required captures or their framed images fails the generator, so a face cannot be forgotten in
 * the README and the region never links a missing file.
 */
internal object WatchFacesSection : Section {
    override val id = "watch-faces"
    override val files = listOf("README.md")

    private val variants = listOf("" to "", "_alarm" to " with a warning alarm", "_night" to " in Night Mode")

    internal fun flavours(ctx: DocsContext): List<String> {
        val block = Regex("""productFlavors \{(.*?)\n    \}""", RegexOption.DOT_MATCHES_ALL)
            .find(ctx.text("wear-watchface/build.gradle.kts"))?.groupValues?.get(1) ?: error("productFlavors block not found")
        return Regex("""create\("([a-z]+)"\)""").findAll(block).map { it.groupValues[1] }.toList()
    }

    private fun name(ctx: DocsContext, flavour: String): String =
        Regex("""<string name="watch_face_name">([^<]+)</string>""")
            .find(ctx.text("wear-watchface/src/$flavour/res/values/strings.xml"))?.groupValues?.get(1)
            ?: error("watch_face_name missing for face '$flavour'")

    override fun render(ctx: DocsContext): String {
        val faces = flavours(ctx)
        require(faces.isNotEmpty()) { "no face flavours found in wear-watchface/build.gradle.kts" }
        return buildString {
            append("| Face | Previews |\n|---|---|\n")
            for (face in faces) {
                val title = name(ctx, face)
                val description = ctx.text("wear-watchface/src/$face/description.txt").trim().replace(Regex("\\s+"), " ")
                val images = variants.mapNotNull { (suffix, alt) ->
                    val capture = ctx.file("docs/screenshots/emulator/watch_face_$face$suffix.png")
                    val file = "watch-face-$face${suffix.replace('_', '-')}.png"
                    val framed = ctx.file("docs/screenshots/readme/$file")
                    // The optional Night image is listed once its capture exists AND the composer has framed it, so the README never links a file
                    // that is not in the repository (a new capture shows up after `./gradlew readmeScreenshots`, which runs before generateDocs).
                    if (suffix == "_night" && !(capture.isFile && framed.isFile)) return@mapNotNull null
                    require(capture.isFile) { "missing capture ${capture.relativeTo(ctx.root).invariantSeparatorsPath}: run tools/wff-shots.sh" }
                    require(framed.isFile) { "missing README image ${framed.relativeTo(ctx.root).invariantSeparatorsPath}: run ./gradlew readmeScreenshots" }
                    "<img src=\"docs/screenshots/readme/$file\" alt=\"$title$alt\" width=\"150\">"
                }
                append("| **$title**<br>$description | ${images.joinToString(" ")} |\n")
            }
            append("\n<sub>The faces are bundled in the watch app and installed from its **Watch faces** page (Wear OS 6, one face at a time). Settings of every face: ")
            append("*Background*, *Theme* (Standard, Ice, Ember, Olive, Night red, Night amber; Tactical also Night vision and Desert sand), *Font* (Flex by default, System, Thin, Light, Condensed, Serif, Monospace), plus *Hands* on the Chrono face and *Time display* (digital or analog hands) on Minimal and Tactical; every complication slot can be changed or cleared. Rendered from the faces on a Wear OS emulator ")
            append("(`tools/wff-shots.sh`), framed by `./gradlew readmeScreenshots`.</sub>")
        }
    }
}
