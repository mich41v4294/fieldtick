import java.security.MessageDigest
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

/*
 * Map search without a map engine: coordinate / Plus code parsing, the offline gazetteer (binary format, builder from a
 * GeoNames dump, prefix reader), the online geocoders (Photon, Nominatim) and the ranking that merges every source.
 * Plain JVM; depends on :core:model (the shared GeoPoint) and OkHttp (already used by :core:terrain).
 */
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    // GeoPoint is the one WGS84 point type of the app (also used by the coverage and sweep code).
    api(project(":core:model"))
    implementation(project(":core:codec"))
    implementation(project(":core:geo"))
    implementation(libs.okhttp)
    implementation(project(":core:net"))
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.core)
    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.kotlinx.coroutines.test)
}

// ---- Offline gazetteer asset (GeoNames, CC BY 4.0) -------------------------------------------------------------------
// The committed asset is app/src/main/assets/gazetteer/places.ftgz. To refresh it:
//   ./gradlew :core:geosearch:generateGazetteer -Pgazetteer.download=true      (fetches the dumps from download.geonames.org)
//   ./gradlew :core:geosearch:generateGazetteer -Pgazetteer.dumps=/path/to/dir (dumps you already have)
// GeoNames republishes its dumps daily, so the inputs cannot be pinned by URL: pin them by checksum instead - with
// tools/gazetteer/sources.sha256 present the task refuses dumps that do not match it, and every run writes places.ftgz.meta
// (input checksums, counts) next to the asset so the same dumps always give the same bytes.
val gazetteerDumps = layout.buildDirectory.dir("gazetteer-src")
val gazetteerFiles = listOf("CZ.zip", "SK.zip", "cities1000.zip")
val downloadGazetteerDumps = tasks.register("downloadGazetteerDumps") {
    onlyIf { providers.gradleProperty("gazetteer.download").isPresent }
    val dir = gazetteerDumps
    doLast {
        val d = dir.get().asFile.also { it.mkdirs() }
        for (name in gazetteerFiles) {
            val target = File(d, name)
            if (target.exists()) continue
            uri("https://download.geonames.org/export/dump/$name").toURL().openStream().use { input -> target.outputStream().use { input.copyTo(it) } }
        }
    }
}
tasks.register<JavaExec>("generateGazetteer") {
    group = "build"
    description = "Builds the offline gazetteer asset from GeoNames dumps (see the comment in core/geosearch/build.gradle.kts)."
    dependsOn(downloadGazetteerDumps)
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("app.fieldtick.geosearch.GazetteerTool")
    val dumps = providers.gradleProperty("gazetteer.dumps").map { File(it) }.orElse(gazetteerDumps.map { it.asFile })
    val pins = rootProject.layout.projectDirectory.file("tools/gazetteer/sources.sha256").asFile
    val out = rootProject.layout.projectDirectory.file("app/src/main/assets/gazetteer/places.ftgz").asFile
    doFirst {
        val dir = dumps.get()
        if (pins.exists() && !providers.gradleProperty("gazetteer.download").isPresent) {
            val expected = pins.readLines().filter { it.isNotBlank() && !it.startsWith("#") }.associate { l -> l.split(Regex("\\s+")).let { it[1] to it[0] } }
            for (name in gazetteerFiles) {
                val actual = MessageDigest.getInstance("SHA-256").digest(File(dir, name).readBytes()).joinToString("") { "%02x".format(it) }
                check(expected[name] == actual) { "$name does not match tools/gazetteer/sources.sha256 (got $actual)" }
            }
        }
        // CZ and SK in full (places, mountains, mines); the neighbours as populated places >1000 inhabitants.
        args = listOf(
            out.path,
            File(dir, "CZ.zip").path + ":CZ",
            File(dir, "SK.zip").path + ":SK",
            File(dir, "cities1000.zip").path + ":PL,DE,AT,HU,UA",
        )
    }
}
