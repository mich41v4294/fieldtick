package app.fieldtick.readme.store

import app.fieldtick.readme.Image
import app.fieldtick.readme.Shadow
import app.fieldtick.readme.graphics2d
import app.fieldtick.readme.toArgb
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.font.FontRenderContext
import java.awt.geom.AffineTransform
import java.awt.geom.Ellipse2D
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.roundToInt
import kotlin.system.exitProcess

/**
 * Composes the Google Play listing images (fastlane supply layout) from the real Robolectric README captures.
 *
 *   StoreAssets <rawBaseDir> <emulatorDir> <FieldTickTheme.kt> <app res dir> <out: fastlane/metadata/android> --fonts <dir> [--require-locales]
 *   (rawBaseDir holds raw/ for English and raw-cs/, raw-sk/ for the other languages: see fieldtick.shotLocale in the root build script)
 *   StoreAssets listing generate|check <fastlane/metadata/android> --root <repo root>
 *   StoreAssets validate <fastlane/metadata/android> --root <repo root>
 *
 * Phone screenshots: 1080 x 2160 (2:1, the tallest ratio Play accepts), the real screen in a rounded container (M3
 * Expressive extra-large-increased corner, 32 dp) on the scheme's primary container, under a headline (Roboto Flex
 * 34 sp, wght 640) and up to two supporting lines (16 sp, wght 400), everything on an 8 dp grid at 2.625 px/dp (420 dpi). No device frame.
 * The colours are read from the app's own palette source. Text is localised per Play locale (en-US, cs-CZ, sk).
 */
fun main(args: Array<String>) {
    if (args.firstOrNull() == "validate") {
        val root = File(args.getOrNull(args.indexOf("--root") + 1) ?: error("--root required"))
        val problems = StoreValidator.validate(File(args.getOrNull(1) ?: error("usage: StoreAssets validate <dir>")), root)
        problems.forEach { System.err.println("FAIL: $it") }
        if (problems.isNotEmpty()) exitProcess(1)
        println("store assets: all checks passed")
        return
    }
    val opts = mutableMapOf<String, String>()
    val pos = mutableListOf<String>()
    run {
        var i = 0
        while (i < args.size) {
            if (args[i] in setOf("--fonts", "--root", "--version")) { opts[args[i]] = args[i + 1]; i += 2 } else if (args[i].startsWith("--")) i++ else pos += args[i++]
        }
    }
    val fontsDir = opts["--fonts"]?.let(::File)
    val root = File(opts["--root"] ?: error("--root <repository root> is required"))
    val facts = ListingFacts.load(root, opts["--version"])
    if (args.firstOrNull() == "listing") {
        // listing generate <out> | listing check <out>
        val templates = File(root, "tools/readme-composer/store-listing")
        val outDir = File(pos[2])
        if (pos[1] == "generate") { ListingText.generate(templates, outDir, facts); Changelogs.generate(templates, outDir); println("store listing texts written to $outDir (${facts.models.size} models, ${facts.families.size} families, version ${facts.version})"); return }
        val problems = ListingText.check(templates, outDir, facts) + Changelogs.check(templates, outDir, facts.version)
        problems.forEach { System.err.println("FAIL: $it") }
        if (problems.isNotEmpty()) exitProcess(1)
        return
    }
    require(pos.size == 5) { "usage: StoreAssets <rawDir> <emulatorDir> <Theme.kt> <app res dir> <out dir> --fonts dir --root dir [--require-locales]" }
    val raw = File(pos[0]); val emulator = File(pos[1]); val themeKt = File(pos[2]); val res = File(pos[3]); val out = File(pos[4])
    ListingText.generate(File(root, "tools/readme-composer/store-listing"), out, facts)
    Changelogs.generate(File(root, "tools/readme-composer/store-listing"), out)
    val fonts = Fonts.load(fontsDir)
    val (light, dark) = Scheme.load(themeKt)
    val rawDirs = mapOf("en-US" to File(raw, "raw"), "cs-CZ" to File(raw, "raw-cs"), "sk" to File(raw, "raw-sk"))
    fun rawFor(locale: String): Map<String, File> {
        val english = rawDirs.getValue("en-US").walkTopDown().filter { it.isFile && it.extension == "png" }.associateBy { it.nameWithoutExtension }
        if (locale == "en-US") return english
        val dir = rawDirs.getValue(locale)
        val own = if (dir.isDirectory) dir.walkTopDown().filter { it.isFile && it.extension == "png" }.associateBy { it.nameWithoutExtension } else emptyMap()
        val missing = english.keys - own.keys
        if (missing.isNotEmpty()) {
            check("--require-locales" !in args) { "$locale: no localised render of $missing in $dir (run tools/store-shots.sh)" }
            println("WARNING: $locale: using the English render for $missing (preview only)")
        }
        return english + own
    }
    val composer = StoreComposer(fonts, light, dark)
    val icon = composer.icon(res)

    for (locale in Listing.locales) {
        val rawFiles = rawFor(locale)
        val dir = File(out, locale).apply { mkdirs() }
        val images = File(dir, "images")
        images.deleteRecursively()
        val phone = File(images, "phoneScreenshots").apply { mkdirs() }
        val wear = File(images, "wearScreenshots").apply { mkdirs() }
        save(icon, File(images, "icon.png"))
        val heroRaw = listOf("phone_group", "phone_live_calm").firstOrNull { it in rawFiles } ?: error("no raw screen for the feature graphic")
        save(composer.featureGraphic(icon, facts.expand(Listing.tagline.getValue(locale), locale), ImageIO.read(rawFiles.getValue(heroRaw))), File(images, "featureGraphic.png"))
        var n = 0
        for (shot in Listing.shots) {
            if (!shot.enabled) { println("  disabled: ${shot.raw.first()}"); continue }
            val name = shot.perLocaleRaw[locale]?.takeIf { it in rawFiles } ?: shot.raw.firstOrNull { it in rawFiles }
            if (name == null) {
                check(shot.optional) { "missing raw screenshot ${shot.raw}: run tools/store-shots.sh" }
                println("  skipped (no screenshot yet): ${shot.raw.first()}")
                continue
            }
            n++
            save(composer.phone(ImageIO.read(rawFiles.getValue(name)), name.endsWith("_dark"), shot.captions.getValue(locale).let { Caption(facts.expand(it.headline, locale), facts.expand(it.sub, locale)) }), File(phone, "$n.png"))
        }
        check(n in 2..8) { "$n phone screenshots; Play takes 2 to 8" }
        var w = 0
        for (name in Listing.wearRaw) { w++; save(composer.wear(ImageIO.read(rawFiles[name] ?: error("missing raw $name in $locale"))), File(wear, "$w.png")) }
        for (name in Listing.wearEmulator) {
            val f = File(emulator, "$name.png"); require(f.isFile) { "missing emulator capture $f" }
            w++; save(composer.wear(ImageIO.read(f)), File(wear, "$w.png"))
        }
        println("$locale: $n phone, $w wear, feature graphic, icon")
    }
}

private fun save(img: BufferedImage, file: File) {
    file.parentFile.mkdirs()
    val rgb = BufferedImage(img.width, img.height, BufferedImage.TYPE_INT_RGB)
    rgb.createGraphics().apply { color = Color.WHITE; fillRect(0, 0, img.width, img.height); drawImage(img, 0, 0, null); dispose() }
    ImageIO.write(rgb, "png", file) // 24-bit, no alpha: what Play wants
}

internal class StoreComposer(private val fonts: Fonts, private val light: Scheme, private val dark: Scheme) {
    private val dpx = 2.625 // 420 dpi
    private fun dp(v: Number) = (v.toDouble() * dpx).roundToInt()

    private fun Color.alpha(a: Double) = Color(red, green, blue, (a * 255).roundToInt())

    private fun textHints(g: java.awt.Graphics2D) {
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON)
    }

    private fun width(text: String, font: Font) = font.getStringBounds(text, FontRenderContext(null, true, true)).width

    /** Greedy word wrap; fails when the text needs more than [maxLines] lines (the caption must be shortened instead). */
    private fun wrap(rawText: String, font: Font, maxPx: Int, maxLines: Int): List<String> {
        // Roboto Flex draws U+00B5 (micro sign) as a slanted mu; the Greek small mu U+03BC is the upright one. Use it everywhere.
        val text = rawText.replace('\u00B5', '\u03BC')
        // No silent fallback: every character must come from the pinned font itself, never from a system font Java2D picks.
        val missing = text.filter { !it.isWhitespace() && !font.canDisplay(it) }
        check(missing.isEmpty()) { "caption '$text' has characters missing from the store font: ${missing.toSet().joinToString { "U+%04X".format(it.code) }}" }
        val lines = mutableListOf<String>()
        var cur = ""
        // One-letter words (Czech and Slovak prepositions: a, v, s, k, z, o, u) stay with the next word, never end a line.
        for (word in text.replace(Regex("(?<![\\p{L}])(\\p{L}) "), "$1\u00A0").split(' ')) {
            val next = if (cur.isEmpty()) word else "$cur $word"
            if (width(next, font) <= maxPx || cur.isEmpty()) cur = next else { lines += cur; cur = word }
        }
        lines += cur
        check(lines.size <= maxLines && lines.all { width(it, font) <= maxPx }) { "caption '$text' needs ${lines.size} lines (max $maxLines): shorten it" }
        return lines
    }

    fun phone(screen: BufferedImage, darkScreen: Boolean, caption: Caption): BufferedImage {
        val s = if (darkScreen) dark else light
        val canvasW = 1080
        val canvasH = 2160
        val img = BufferedImage(canvasW, canvasH, BufferedImage.TYPE_INT_ARGB)
        img.graphics2d().apply { color = s["primaryContainer"]; fillRect(0, 0, canvasW, canvasH); dispose() }

        val margin = dp(32)
        // Real screen: top at 200 dp, bottom margin 32 dp, width follows the capture's aspect ratio.
        val top = dp(200)
        val sh = canvasH - top - dp(32)
        val sw = (sh.toDouble() * screen.width / screen.height).roundToInt()
        val x = (canvasW - sw) / 2
        val shape = RoundRectangle2D.Double(x.toDouble(), top.toDouble(), sw.toDouble(), sh.toDouble(), 2.0 * dp(32), 2.0 * dp(32))
        Shadow.cast(img, shape, blur = dp(24).toDouble(), dy = dp(8).toDouble(), alpha = 0.22)
        val scaled = Image.resize(toArgb(screen), sw, sh)
        val g = img.graphics2d()
        textHints(g)
        val placed = BufferedImage(canvasW, canvasH, BufferedImage.TYPE_INT_ARGB)
        placed.createGraphics().apply { drawImage(scaled, x, top, null); dispose() }
        g.drawImage(Image.masked(placed, shape), 0, 0, null)

        // Caption: headline 34 sp / 42 dp, sub 16 sp / 24 dp, up to two lines, 8 dp apart, left aligned on the 32 dp margin.
        val textW = canvasW - 2 * margin
        val hFont = fonts.headline(dp(34).toFloat())
        val sFont = fonts.regular(dp(16).toFloat())
        val hLines = wrap(caption.headline, hFont, textW, 2)
        val sLines = wrap(caption.sub, sFont, textW, 2)
        var y = dp(48)
        g.font = hFont
        g.color = s["onPrimaryContainer"]
        for (line in hLines) { g.drawString(line, margin.toFloat(), baseline(g, y, dp(42)).toFloat()); y += dp(42) }
        y += dp(8)
        g.font = sFont
        g.color = s["onPrimaryContainer"].alpha(0.78)
        for (line in sLines) { g.drawString(line, margin.toFloat(), baseline(g, y, dp(24)).toFloat()); y += dp(24) }
        check(y <= top - dp(8)) { "caption block collides with the screen" }
        g.dispose()
        return img
    }

    private fun baseline(g: java.awt.Graphics2D, top: Int, lineHeight: Int): Int {
        val m = g.fontMetrics
        return top + (lineHeight + m.ascent - m.descent) / 2
    }

    /** The launcher icon as the full-bleed 512 x 512 Play icon (Play applies its own mask). */
    fun icon(res: File): BufferedImage {
        val bg = Regex("name=\"ic_launcher_background\">#([0-9A-Fa-f]{8})<").find(File(res, "values/colors.xml").readText())!!.groupValues[1]
        val fg = File(res, "drawable/ic_launcher_foreground.xml").readText()
        fun attr(name: String) = Regex("android:$name=\"([^\"]+)\"").find(fg)?.groupValues?.get(1)
        val path = SvgPath.parse(attr("pathData")!!)
        val fill = Color(attr("fillColor")!!.removePrefix("#").toLong(16).toInt(), true)
        val tx = attr("translateX")?.toDouble() ?: 0.0
        val ty = attr("translateY")?.toDouble() ?: 0.0
        val sc = attr("scaleX")?.toDouble() ?: 1.0
        val viewport = attr("viewportWidth")!!.toDouble()
        val size = 512
        val img = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
        val g = img.graphics2d()
        g.color = Color(bg.toLong(16).toInt(), true)
        g.fillRect(0, 0, size, size)
        val at = AffineTransform().apply { scale(size / viewport, size / viewport); translate(tx, ty); scale(sc, sc) }
        g.color = fill
        g.fill(SvgPath.transformed(path, at))
        g.dispose()
        return img
    }

    /**
     * 1024 x 500. Left: icon, wordmark and tagline. Right: the top of a real screen in a rounded container, in front of a
     * tertiary-container "cookie" (an M3 Expressive shape), on the primary container. Everything essential stays 48 px or more
     * from the edges (Play crops and overlays the edges on some surfaces); only the cookie and the shadow come closer.
     */
    fun featureGraphic(icon: BufferedImage, tagline: String, screen: BufferedImage): BufferedImage {
        val s = light
        val w = 1024
        val h = 500
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        val g = img.graphics2d()
        textHints(g)
        g.color = s["primaryContainer"]
        g.fillRect(0, 0, w, h)

        // Accent: a nine-lobed cookie, tertiary container, behind the screen.
        val cx = 806.0
        val cy = 250.0
        val cookie = java.awt.geom.Path2D.Double()
        for (i in 0..360) {
            val t = Math.toRadians(i.toDouble())
            val r = 214.0 * (1 + 0.035 * kotlin.math.cos(9 * t))
            val x = cx + r * kotlin.math.cos(t)
            val y = cy + r * kotlin.math.sin(t)
            if (i == 0) cookie.moveTo(x, y) else cookie.lineTo(x, y)
        }
        cookie.closePath()
        g.color = s["tertiaryContainer"]
        g.fill(cookie)

        // Real screen, top part only (status bar to the hero value), 280 x 360 px, 40 px corner.
        val cw = 280
        val ch = 360
        val cardX = (cx - cw / 2).roundToInt()
        val cardY = (cy - ch / 2).roundToInt()
        val srcH = (screen.width.toDouble() * ch / cw).roundToInt().coerceAtMost(screen.height)
        val crop = Image.resize(toArgb(screen).getSubimage(0, 0, screen.width, srcH), cw, ch)
        val card = RoundRectangle2D.Double(cardX.toDouble(), cardY.toDouble(), cw.toDouble(), ch.toDouble(), 80.0, 80.0)
        Shadow.cast(img, card, blur = 28.0, dy = 10.0, alpha = 0.25)
        val layer = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        layer.createGraphics().apply { drawImage(crop, cardX, cardY, null); dispose() }
        val g2 = img.graphics2d()
        g2.drawImage(Image.masked(layer, card), 0, 0, null)
        g2.dispose()

        // Left column: x 80 .. 560.
        val left = 80
        val colW = 480
        val tile = 104
        val wordFont = fonts.wordmark(72f)
        val tagFont = fonts.regular(28f)
        val tagLines = wrap(tagline, tagFont, colW, 3)
        val blockH = tile + 24 + 72 + 8 + tagLines.size * 38
        var y = (h - blockH) / 2
        val shape = RoundRectangle2D.Double(left.toDouble(), y.toDouble(), tile.toDouble(), tile.toDouble(), 32.0, 32.0)
        g.drawImage(Image.masked(placeIcon(icon, left, y, tile, w, h), shape), 0, 0, null)
        y += tile + 24
        g.color = s["onPrimaryContainer"]
        g.font = wordFont
        g.drawString("FieldTick", left.toFloat(), baseline(g, y, 72).toFloat())
        y += 72 + 8
        g.font = tagFont
        g.color = s["onPrimaryContainer"].alpha(0.85)
        for (line in tagLines) { g.drawString(line, left.toFloat(), baseline(g, y, 38).toFloat()); y += 38 }
        g.dispose()
        return img
    }

    private fun placeIcon(icon: BufferedImage, x: Int, y: Int, size: Int, w: Int, h: Int): BufferedImage {
        val out = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        out.createGraphics().apply { drawImage(Image.resize(icon, size, size), x, y, null); dispose() }
        return out
    }

    /** A Wear OS screenshot: 512 x 512, the round capture centred on black. */
    fun wear(src: BufferedImage): BufferedImage {
        val size = 512
        val k = size.toDouble() / maxOf(src.width, src.height)
        val w = (src.width * k).roundToInt()
        val h = (src.height * k).roundToInt()
        val scaled = Image.resize(toArgb(src), w, h)
        val img = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
        val g = img.graphics2d()
        g.color = Color.BLACK
        g.fillRect(0, 0, size, size)
        val layer = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
        layer.createGraphics().apply { drawImage(scaled, (size - w) / 2, (size - h) / 2, null); dispose() }
        g.drawImage(Image.masked(layer, Ellipse2D.Double(0.0, 0.0, size.toDouble(), size.toDouble())), 0, 0, null)
        g.dispose()
        return img
    }
}
