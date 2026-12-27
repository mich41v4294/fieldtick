package app.fieldtick.readme.detectors

/** The one place that names the GitHub repository the gallery images are served from. */
internal const val GITHUB_REPOSITORY = "mich41v4294/fieldtick"

/** Branch the store-assets workflow force-pushes the generated Play images to (an orphan branch, see docs/RELEASING.md). */
internal const val STORE_ASSETS_BRANCH = "store-assets"

/**
 * README gallery of the Google Play listing images. The images live on the orphan branch [STORE_ASSETS_BRANCH]
 * (layout `<locale>/featureGraphic.png`, `<locale>/phone/1..8.png`, `<locale>/wear/1..5.png`), never in main's history.
 * The text depends only on that layout, so it is deterministic and needs no image locally. `?raw=true` blob links work
 * while the repository is private (for viewers with access) and once it is public. Shown: the feature graphic and
 * screenshots 1 to 6 (always present; the optional group-mode shot only shifts which scene is where).
 */
internal object StoreGallerySection : Section {
    override val id = "store-gallery"
    override val files = listOf("README.md")

    private fun url(path: String) = "https://github.com/$GITHUB_REPOSITORY/blob/$STORE_ASSETS_BRANCH/$path?raw=true"
    private fun tree(path: String) = "https://github.com/$GITHUB_REPOSITORY/tree/$STORE_ASSETS_BRANCH/$path"

    override fun render(ctx: DocsContext): String = buildString {
        append("<p align=\"center\"><img src=\"${url("en-US/featureGraphic.png")}\" alt=\"FieldTick Google Play feature graphic\" width=\"720\"></p>\n\n")
        append("<p align=\"center\">\n")
        for (i in 1..6) append("  <img src=\"${url("en-US/phone/$i.png")}\" alt=\"Google Play screenshot $i\" width=\"150\">\n")
        append("</p>\n\n")
        append("<sub>Generated in CI from the app's real screens (`store-assets` workflow) and kept on the `$STORE_ASSETS_BRANCH` branch, ")
        append("not in the history of `main`. All images: [English](${tree("en-US")}), [Čeština](${tree("cs-CZ")}), [Slovenčina](${tree("sk")}).</sub>")
    }
}
