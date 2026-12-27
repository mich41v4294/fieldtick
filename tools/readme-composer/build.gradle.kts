import java.net.URI
import java.security.MessageDigest
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

/**
 * Turns the raw README screenshots (rendered by the `*ReadmeShots` Robolectric tests) into the
 * framed, downscaled PNGs under docs/screenshots/readme/. Pure JVM (java.awt + ImageIO), no text
 * rendering, so the output depends only on the input pixels.
 *
 * `./gradlew readmeScreenshots` records the suite and composes the images.
 */
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    testImplementation(libs.junit)
    testImplementation(libs.truth)
}

/** Modules with `*ReadmeShots` tests (see the root build script for the test filter). */
val readmeShotModules = listOf(
    ":app",
    ":wear",
    ":feature:live",
    ":feature:spectrum",
    ":feature:sessions",
    ":feature:settings",
    ":feature:detectorinfo",
)

val rawDir = rootProject.layout.buildDirectory.dir("readme-screenshots/raw")
// Watch Face Format faces: emulator captures (tools/wff-shots.sh), not Robolectric renders.
val emulatorDir = rootProject.layout.projectDirectory.dir("docs/screenshots/emulator")
val outDir = rootProject.layout.projectDirectory.dir("docs/screenshots/readme")

tasks.register<JavaExec>("readmeScreenshots") {
    group = "documentation"
    description = "Records the README screenshot suite and writes the framed images to docs/screenshots/readme/."
    dependsOn(readmeShotModules.map { "$it:testDebugUnitTest" })
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("app.fieldtick.readme.ComposerKt")
    jvmArgs("-Djava.awt.headless=true")
    args(rawDir.get().asFile.absolutePath, outDir.asFile.absolutePath, emulatorDir.asFile.absolutePath)
    inputs.dir(rawDir)
    inputs.dir(emulatorDir)
    outputs.dir(outDir)
}

// ---- Google Play listing images (fastlane supply layout) ---------------------------------------
// Composed by app.fieldtick.readme.store from raw captures rendered once per language (tools/store-shots.sh, see
// docs/RELEASING.md, "Play listing assets"). Output: fastlane/metadata/android/<locale>/images/ (git-ignored; CI uploads it).
val storeDir = rootProject.layout.projectDirectory.dir("fastlane/metadata/android")

// Typeface: Roboto Flex 3.200 (SIL OFL 1.1), a PINNED, checksummed build-tool input. It is downloaded once into build/store-fonts
// and never ships in an APK or in the artifacts. Java2D cannot set variable-font axes, so three static instances are cut
// from it with fontTools (pip, pinned): headline (wght 640, wdth 96, opsz 36), body (400, 100, 16), wordmark (700, 94, 72).
val robotoFlexUrl = "https://raw.githubusercontent.com/googlefonts/roboto-flex/3.200/fonts/" +
    "RobotoFlex%5BGRAD%2CXOPQ%2CXTRA%2CYOPQ%2CYTAS%2CYTDE%2CYTFI%2CYTLC%2CYTUC%2Copsz%2Cslnt%2Cwdth%2Cwght%5D.ttf"
val robotoFlexSha256 = "94a7ea95ccee28c54885a507e3cc0a534ce41ec61d413935df0e07261a7ffe63"
val fontToolsVersion = "4.61.1"
val storeFontsDir = rootProject.layout.buildDirectory.dir("store-fonts")

tasks.register("prepareStoreFonts") {
    group = "documentation"
    description = "Fetches the pinned Roboto Flex (SHA-256 verified, cached) and cuts the static instances the store composer uses."
    val dir = storeFontsDir
    outputs.dir(dir)
    doLast {
        fun sha256(f: File) = MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }
        val out = dir.get().asFile.apply { mkdirs() }
        val variable = File(out, "RobotoFlex-3.200.ttf")
        if (!variable.isFile || sha256(variable) != robotoFlexSha256) {
            logger.lifecycle("Downloading Roboto Flex 3.200")
            val tmp = File(out, "download.tmp")
            URI(robotoFlexUrl).toURL().openStream().use { input -> tmp.outputStream().use { input.copyTo(it) } }
            check(sha256(tmp) == robotoFlexSha256) { "Roboto Flex checksum mismatch (got ${sha256(tmp)}); refusing to use it" }
            tmp.renameTo(variable)
        }
        fun run(vararg cmd: String) {
            val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
            val log = p.inputStream.bufferedReader().readText()
            check(p.waitFor() == 0) { "${cmd.joinToString(" ")} failed:\n$log" }
        }
        val others = listOf("GRAD", "XOPQ", "XTRA", "YOPQ", "YTAS", "YTDE", "YTFI", "YTLC", "YTUC", "slnt").map { "$it=drop" }
        val instances = mapOf(
            "Headline" to listOf("wght=640", "wdth=96", "opsz=36"),
            "Body" to listOf("wght=400", "wdth=100", "opsz=16"),
            "Wordmark" to listOf("wght=700", "wdth=94", "opsz=72"),
        )
        if (instances.keys.all { File(out, "RobotoFlex-$it.ttf").isFile }) return@doLast
        var python = "python3"
        val hasFontTools = ProcessBuilder(python, "-c", "import fontTools; assert fontTools.version == '$fontToolsVersion'").start().waitFor() == 0
        if (!hasFontTools) {
            val venv = File(out, "venv")
            run(python, "-m", "venv", venv.absolutePath)
            python = File(venv, "bin/python").absolutePath
            run(python, "-m", "pip", "install", "--quiet", "fonttools==$fontToolsVersion")
        }
        for ((name, axes) in instances) {
            run(python, "-m", "fontTools.varLib.instancer", variable.absolutePath, *axes.toTypedArray(), *others.toTypedArray(),
                "-o", File(out, "RobotoFlex-$name.ttf").absolutePath)
        }
    }
}

tasks.register<JavaExec>("storeAssets") {
    group = "documentation"
    description = "Composes the Google Play listing images into fastlane/metadata/android/ from the raw captures. " +
        "Render them first, once per language, with tools/store-shots.sh (the tests run with -Pfieldtick.shotLocale=<lang>)."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("app.fieldtick.readme.store.StoreAssetsKt")
    jvmArgs("-Djava.awt.headless=true")
    dependsOn("prepareStoreFonts")
    val require = providers.gradleProperty("store.requireLocales").isPresent
    val storeVersion = providers.gradleProperty("store.version")
    argumentProviders.add(CommandLineArgumentProvider {
        buildList {
            add(rootProject.layout.buildDirectory.dir("readme-screenshots").get().asFile.absolutePath)
            add(emulatorDir.asFile.absolutePath)
            add(rootProject.file("core/designsystem/src/main/kotlin/app/fieldtick/designsystem/Theme.kt").absolutePath)
            add(rootProject.file("app/src/main/res").absolutePath)
            add(storeDir.asFile.absolutePath)
            add("--root"); add(rootProject.projectDir.absolutePath)
            if (storeVersion.isPresent) { add("--version"); add(storeVersion.get()) }
            add("--fonts"); add(storeFontsDir.get().asFile.absolutePath)
            if (require) add("--require-locales")
        }
    })
    inputs.dir(rootProject.layout.buildDirectory.dir("readme-screenshots"))
    inputs.dir(emulatorDir)
    outputs.dir(storeDir)
}

tasks.register<JavaExec>("checkStoreAssets") {
    group = "verification"
    description = "Validates the Play listing texts and images (sizes, limits, banned words)."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("app.fieldtick.readme.store.StoreAssetsKt")
    jvmArgs("-Djava.awt.headless=true")
    args("validate", storeDir.asFile.absolutePath, "--root", rootProject.projectDir.absolutePath)
}

// Listing texts (fastlane/metadata/android/<locale>/*.txt, tracked) are rendered from tools/readme-composer/store-listing/ templates;
// detector counts and names come from the driver metadata, so they cannot drift. generateDocs / checkDocs include these.
tasks.register<JavaExec>("generateStoreListing") {
    group = "documentation"
    description = "Renders the Play listing texts from the templates and the driver metadata."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("app.fieldtick.readme.store.StoreAssetsKt")
    val version = providers.gradleProperty("store.version")
    argumentProviders.add(CommandLineArgumentProvider {
        buildList {
            addAll(listOf("listing", "generate", storeDir.asFile.absolutePath, "--root", rootProject.projectDir.absolutePath))
            if (version.isPresent) { add("--version"); add(version.get()) }
        }
    })
    outputs.upToDateWhen { false }
}
tasks.register<JavaExec>("checkStoreListing") {
    group = "verification"
    description = "Fails when the tracked Play listing texts are stale or a template contains a literal detector count."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("app.fieldtick.readme.store.StoreAssetsKt")
    args("listing", "check", storeDir.asFile.absolutePath, "--root", rootProject.projectDir.absolutePath)
    outputs.upToDateWhen { false }
}
