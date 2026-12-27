package app.fieldtick.readme.store

import java.io.File
import javax.imageio.ImageIO

/** Checks the fastlane tree against Google Play's listing limits and this project's copy rules. */
internal object StoreValidator {
    private const val MAX_IMAGE_BYTES = 8L * 1024 * 1024
    private val banned = listOf(
        "revolutionary", "seamless", "unleash", "empower", "game-changing", "game changing", "cutting-edge", "best-in-class",
        "revoluční", "bezproblémov", "revolučný", "bezproblémov",
    )

    fun validate(root: File, repo: File): List<String> {
        val p = mutableListOf<String>()
        p += ListingText.check(File(repo, "tools/readme-composer/store-listing"), root, ListingFacts.load(repo))
        for (locale in Listing.locales) {
            val d = File(root, locale)
            if (!d.isDirectory) { p += "$locale: directory missing"; continue }
            fun text(name: String) = File(d, name).takeIf { it.isFile }?.readText()?.trimEnd('\n') ?: run { p += "$locale/$name missing"; "" }
            val title = text("title.txt"); val short = text("short_description.txt"); val full = text("full_description.txt")
            if (title.isEmpty() || title.codePointCount(0, title.length) > 30) p += "$locale: title must be 1-30 characters"
            if (short.isEmpty() || short.codePointCount(0, short.length) > 80) p += "$locale: short description must be 1-80 characters"
            if (full.isEmpty() || full.codePointCount(0, full.length) > 4000) p += "$locale: full description must be 1-4000 characters"
            for ((name, t) in listOf("title" to title, "short" to short, "full" to full)) {
                banned.firstOrNull { t.contains(it, ignoreCase = true) }?.let { p += "$locale: $name contains the banned word '$it'" }
                if (t.any { Character.isSurrogate(it) || it.code in 0x2190..0x2BFF || it.code in 0xFE00..0xFE0F }) p += "$locale: $name contains emoji or pictographs"
            }
            if (!full.contains("dosimet", ignoreCase = true) && !full.contains("dozimet", ignoreCase = true)) p += "$locale: full description must say it is not a certified dosimeter"
            if (!full.contains("RadiaCode")) p += "$locale: full description must name the supported detector families"

            val images = File(d, "images")
            fun check(f: File, w: Int?, h: Int?, minSide: Int = 320, maxSide: Int = 3840, ratioMax: Double = 2.0) {
                if (!f.isFile) { p += "$locale: ${f.relativeTo(root)} missing"; return }
                val rel = f.relativeTo(root)
                if (f.length() > MAX_IMAGE_BYTES) p += "$rel: ${f.length()} bytes exceeds 8 MB"
                val img = ImageIO.read(f) ?: run { p += "$rel: unreadable PNG"; return }
                if (img.colorModel.hasAlpha()) p += "$rel: has an alpha channel (Play wants 24-bit)"
                if (w != null && (img.width != w || img.height != h)) p += "$rel: ${img.width}x${img.height}, expected ${w}x$h"
                if (w == null) {
                    val lo = minOf(img.width, img.height); val hi = maxOf(img.width, img.height)
                    if (lo < minSide || hi > maxSide || hi > ratioMax * lo) p += "$rel: ${img.width}x${img.height} outside Play limits (320-3840 px, ratio at most 2:1)"
                }
            }
            check(File(images, "icon.png"), 512, 512)
            check(File(images, "featureGraphic.png"), 1024, 500)
            val phone = File(images, "phoneScreenshots").listFiles { f -> f.extension == "png" }.orEmpty().sortedBy { it.name }
            if (phone.size !in 2..8) p += "$locale: ${phone.size} phone screenshots, Play takes 2 to 8"
            phone.forEach { check(it, 1080, 2160) }
            val wear = File(images, "wearScreenshots").listFiles { f -> f.extension == "png" }.orEmpty().sortedBy { it.name }
            if (wear.size !in 1..8) p += "$locale: ${wear.size} wear screenshots, expected 1 to 8"
            wear.forEach { check(it, 512, 512) }
        }
        return p
    }
}
