package app.fieldtick.settings.ui

import app.fieldtick.map.LidarSources
import app.fieldtick.map.MapLayerProvider
import app.fieldtick.map.TileProvider
import com.google.common.truth.Truth.assertWithMessage
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Test

/**
 * Guards the in-app open-source/data-source list ([CuratedNotices]) against silent omission:
 * every detector protocol source, map/imagery/community data source and bundled library that
 * FieldTick genuinely uses must have an entry here, matching NOTICE and the :feature:map source
 * registries. A new [TileProvider], [MapLayerProvider] or [LidarProvider] without a matching
 * notice fails this test until the list (and NOTICE) are updated.
 */
class AboutNoticesTest {

    private val names: Set<String> get() = CuratedNotices.map { it.name }.toSet()

    @Test fun `the required sources are listed`() {
        // Detector protocol knowledge (NOTICE: ScintiCore driver section).
        val scinti = CuratedNotices.single { it.name == "ScintiCore" }
        assertWithMessage("ScintiCore repository").that(scinti.url).isEqualTo("https://github.com/OK1GAL/ScintiCore_V1")
        assertWithMessage("ScintiCore software licence").that(scinti.license).isEqualTo("MIT")
        assertWithMessage("ScintiCore copyright holder").that(scinti.holder).contains("ok1gal")
        // Community data sources (NOTICE: Community map data section; :feature:zhava, :feature:safecast).
        assertUrlListed("https://www.zhavamista.cz", "Žhavá místa")
        assertUrlListed("https://safecast.org/data/", "Safecast")
        assertUrlListed("https://odlinfo.bfs.de", "BfS ODL")
        // Libraries are not curated: they come from the generated dependency list (see the LibraryNotices tests below).
        // Anchors that must never disappear.
        listOf(
            "https://github.com/cdump/radiacode",
            "https://github.com/303Bryan/ha-radiacode",
            "https://openfreemap.org",
            "https://www.openstreetmap.org/copyright",
        ).forEach { assertUrlListed(it, it) }
    }

    @Test fun `curated notices never list a library of the dependency graph`() {
        // Maven artifacts (AppAuth, MapLibre, OkHttp, HiveMQ, ...) are credited from the generated list so
        // they follow the build configuration; a curated copy would credit them in builds that do not contain them.
        val libraryNames = listOf("AppAuth", "MapLibre Native", "OkHttp", "HiveMQ", "usb-serial-for-android", "Google Play services", "Kotlin", "Android Jetpack")
        libraryNames.forEach { lib ->
            assertWithMessage("curated notice for the library $lib").that(names.filter { it.contains(lib, ignoreCase = true) }).isEmpty()
        }
    }

    @Test fun `generated library list is parsed`() {
        val tsv = "AndroidX libraries (Apache-2.0)\tApache-2.0\thttps://developer.android.com/jetpack\t174\t\n" +
            "usb-serial-for-android\tMIT\thttps://github.com/mik3y/usb-serial-for-android\t1\tcom.github.mik3y:usb-serial-for-android:3.12.0\n" +
            "broken line\n" +
            "no-https\tMIT\thttp://example.org\t1\t\n"
        val libs = parseLibraryNotices(tsv)
        assertWithMessage("parsed names").that(libs.map { it.name }).containsExactly("AndroidX libraries (Apache-2.0)", "usb-serial-for-android").inOrder()
        assertWithMessage("group count").that(libs[0].count).isEqualTo(174)
        assertWithMessage("single artifact detail").that(libs[1].detail).isEqualTo("com.github.mik3y:usb-serial-for-android:3.12.0")
        assertWithMessage("licence").that(libs[1].licence).isEqualTo("MIT")
    }

    @Test fun `an unreadable library asset yields an empty list`() {
        assertWithMessage("empty tsv").that(parseLibraryNotices("")).isEmpty()
    }

    @Test fun `every tile provider has a notice`() {
        // Exhaustive: adding a TileProvider fails here until the in-app list covers it.
        assertWithMessage("tile provider coverage map").that(tileProviderNoticeNames.keys).isEqualTo(TileProvider.entries.toSet())
        tileProviderNoticeNames.forEach { (provider, noticeName) ->
            assertWithMessage("tile provider $provider").that(names).contains(noticeName)
        }
    }

    @Test fun `every optional map layer is listed`() {
        MapLayerProvider.entries.forEach { provider ->
            assertUrlListed(provider.attribution.url, "${provider.name} attribution")
        }
        // The global satellite and tourist layers specifically (EOX Sentinel-2, OpenTopoMap).
        assertWithMessage("global satellite layer notice").that(names).contains("EOX Sentinel-2 cloudless")
        assertWithMessage("tourist layer notice").that(names).contains("OpenTopoMap")
    }

    @Test fun `every national lidar terrain source is listed`() {
        LidarSources.ALL.forEach { provider ->
            assertUrlListed(provider.attribution.url, "lidar source ${provider.id} attribution")
        }
    }

    @Test fun `notices are structurally complete`() {
        assertWithMessage("notice names").that(CuratedNotices.map { it.name }).containsNoDuplicates()
        CuratedNotices.forEach { notice ->
            assertWithMessage("name of $notice").that(notice.name).isNotEmpty()
            assertWithMessage("holder of ${notice.name}").that(notice.holder).isNotEmpty()
            assertWithMessage("url of ${notice.name}").that(notice.url).startsWith("https://")
            assertWithMessage("usage label of ${notice.name}").that(notice.usage).isNotEqualTo(0)
            // The summary renders license ?: stringResource(licenseRes); exactly one must exist.
            assertWithMessage("licence of ${notice.name} (one of license/licenseRes required)")
                .that(notice.license == null).isNotEqualTo(notice.licenseRes == 0)
        }
    }

    @Test fun `usage strings exist in english czech and slovak`() {
        val resDirs = LOCALES.map { aboutStrings(it) }
        val defaultNames = stringNames(resDirs[0])
        // A string added to the default locale but forgotten in cs/sk fails the set comparison.
        LOCALES.drop(1).forEachIndexed { index, locale ->
            assertWithMessage("strings_about.xml ($locale) matches the default string set")
                .that(stringNames(resDirs[index + 1])).isEqualTo(defaultNames)
        }
        // The labels backing the notices added for ScintiCore, the community sources, the global
        // satellite/tourist layers and the bundled libraries.
        val required = listOf(
            "about_use_scinticore",
            "about_use_community_zhava",
            "about_use_community_safecast",
            "about_use_community_bfs",
            "about_use_satellite_global",
            "about_use_tourist",
        )
        resDirs.forEach { dir ->
            val strings = stringValues(dir)
            required.forEach { name ->
                assertWithMessage("$name in $dir").that(strings[name]).isNotEmpty()
            }
        }
    }

    private fun assertUrlListed(url: String, description: String) {
        assertWithMessage("in-app notice for $description ($url)")
            .that(CuratedNotices.any { it.url.normalized() == url.normalized() }).isTrue()
    }

    private companion object {
        val LOCALES = listOf("", "values-cs", "values-sk")

        /** TileProvider → the in-app notice that must represent it (name match). */
        val tileProviderNoticeNames = mapOf(
            TileProvider.OPENFREEMAP to "OpenFreeMap",
            TileProvider.AWS_TERRAIN to "Terrain Tiles (AWS Open Data)",
            TileProvider.CUZK to "ČÚZK",
            TileProvider.GKU_SK to "GKÚ Bratislava / ÚGKK SR",
            TileProvider.GKU_DMR_SK to "GKÚ Bratislava / ZBGIS DMR 5.0",
            TileProvider.FREEMAP_SK to "Freemap Slovakia / ÚGKK SR DMR 5.0",
            TileProvider.GUGIK_PL to "GUGiK / Geoportal Poland",
            TileProvider.BKG_DE to "GeoBasis-DE / BKG",
            TileProvider.BASEMAP_AT to "basemap.at / Geoland",
            TileProvider.LECHNER_HU to "Lechner Knowledge Center",
            TileProvider.GURS_SI to "GURS / e-prostor Slovenia",
            TileProvider.SWISSTOPO_CH to "swisstopo / swissALTI3D",
            TileProvider.IGN_FR to "IGN Géoplateforme / LiDAR HD",
            TileProvider.IGN_ES to "IGN-CNIG / PNOA-LiDAR",
            TileProvider.DIGITAAL_VLAANDEREN_BE to "Digitaal Vlaanderen / DHMV II",
            TileProvider.SPW_WALLONIE_BE to "SPW Wallonie / MNT LiDAR",
            TileProvider.ENVIRONMENT_AGENCY_GB to "Environment Agency / LIDAR composite",
            TileProvider.AHN_NL to "AHN / Esri Nederland",
            TileProvider.SOUTH_TYROL_IT to "Autonome Provinz Bozen – Südtirol",
            TileProvider.EOX_SENTINEL2 to "EOX Sentinel-2 cloudless",
            TileProvider.OPEN_TOPO_MAP to "OpenTopoMap",
        )

        fun String.normalized(): String = trim().trimEnd('/')

        /** Locates feature/settings/src/main/res regardless of the test's working directory. */
        fun aboutStrings(localeDir: String): Path {
            val relative = if (localeDir.isEmpty()) "values" else localeDir
            val leaf = Paths.get("src/main/res/$relative/strings_about.xml")
            if (Files.exists(leaf)) return leaf
            var dir: Path? = Paths.get("").toAbsolutePath()
            repeat(6) {
                val candidate = dir?.resolve("feature/settings/src/main/res/$relative/strings_about.xml")
                if (candidate != null && Files.exists(candidate)) return candidate
                dir = dir?.parent
            }
            throw AssertionError("strings_about.xml ($relative) not found from ${Paths.get("").toAbsolutePath()}")
        }

        fun stringNames(file: Path): Set<String> = stringValues(file).keys

        fun stringValues(file: Path): Map<String, String> {
            val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file.toFile())
            val list = document.getElementsByTagName("string")
            val result = LinkedHashMap<String, String>()
            for (i in 0 until list.length) {
                val element = list.item(i) as org.w3c.dom.Element
                result[element.getAttribute("name")] = (element.textContent ?: "").trim()
            }
            return result
        }
    }
}