package app.fieldtick.ui.location

import app.fieldtick.geosearch.GeoLinkResult
import app.fieldtick.geosearch.LinkSource
import app.fieldtick.model.SharingConfig
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class LocationInteropTest {
    // ---- blur rules ----
    @Test fun openPlacesAreExactAndNeverAsked() {
        val r = ShareLocationRequest(50.37291, 12.91863, "Waypoint")
        assertThat(LocationSharePolicy.asksPrecision(r.privacy)).isFalse()
        val p = LocationSharePolicy.resolve(r, exact = false, settingBlurM = 500)
        assertThat(p.lat).isEqualTo(50.37291); assertThat(p.lon).isEqualTo(12.91863); assertThat(p.radiusM).isEqualTo(0)
    }

    @Test fun nullIslandIsPassedThroughInsteadOfCrashingTheBlur() {
        val r = ShareLocationRequest(0.0, 0.0, privacy = LocationPrivacy.FIND_PUBLIC)
        val p = LocationSharePolicy.resolve(r, exact = false, settingBlurM = 500)
        assertThat(p.radiusM).isEqualTo(0)
        assertThat(p.lat).isEqualTo(0.0)
    }

    @Test fun findsAskAndDefaultsFollowVisibility() {
        assertThat(LocationSharePolicy.asksPrecision(LocationPrivacy.FIND_PRIVATE)).isTrue()
        assertThat(LocationSharePolicy.asksPrecision(LocationPrivacy.FIND_PUBLIC)).isTrue()
        assertThat(LocationSharePolicy.defaultExact(LocationPrivacy.FIND_PRIVATE)).isTrue()
        assertThat(LocationSharePolicy.defaultExact(LocationPrivacy.FIND_PUBLIC)).isFalse()
    }

    @Test fun approximateUsesSettingBlurButNeverBelowTheMinimum() {
        assertThat(LocationSharePolicy.approximateMeters(500)).isEqualTo(500)
        assertThat(LocationSharePolicy.approximateMeters(0)).isEqualTo(SharingConfig.MIN_PUBLISH_BLUR_M)
        assertThat(LocationSharePolicy.approximateMeters(20)).isEqualTo(SharingConfig.MIN_PUBLISH_BLUR_M)
    }

    @Test fun approximateShareMovesThePointAndExactDoesNot() {
        val r = ShareLocationRequest(50.37291, 12.91863, "Find", LocationPrivacy.FIND_PRIVATE)
        val exact = LocationSharePolicy.resolve(r, exact = true, settingBlurM = 500)
        assertThat(exact.lat).isEqualTo(50.37291); assertThat(exact.radiusM).isEqualTo(0)
        val blurred = LocationSharePolicy.resolve(r, exact = false, settingBlurM = 500)
        assertThat(blurred.radiusM).isEqualTo(500)
        assertThat(blurred.lat).isNotEqualTo(50.37291)
        // Same cell, same answer: repeated shares never average out to the true spot.
        assertThat(LocationSharePolicy.resolve(r.copy(lat = 50.3730, lon = 12.9187), false, 500).lat).isEqualTo(blurred.lat)
    }

    // ---- intents ----
    @Test fun viewGeoAndMapLinks() {
        val geo = LocationIntents.resultOf("android.intent.action.VIEW", "geo:50.1,14.2?q=50.1,14.2(Mine)&z=15", null, false, null)
        assertThat(geo).isInstanceOf(GeoLinkResult.Found::class.java)
        assertThat((geo as GeoLinkResult.Found).location.label).isEqualTo("Mine")
        val mapy = LocationIntents.resultOf("android.intent.action.VIEW", "https://mapy.cz/zakladni?x=14.4&y=50.08&z=15", null, false, null)
        assertThat((mapy as GeoLinkResult.Found).location.source).isEqualTo(LinkSource.MAPY)
    }

    @Test fun sharedTextWithALinkOrCoordinates() {
        val r = LocationIntents.resultOf("android.intent.action.SEND", null, "Café\nhttps://www.google.com/maps/@50.08,14.42,17z", false, "text/plain")
        assertThat((r as GeoLinkResult.Found).location.lat).isWithin(1e-6).of(50.08)
        assertThat(LocationIntents.resultOf("android.intent.action.SEND", null, "50.08, 14.42", false, "text/plain")).isInstanceOf(GeoLinkResult.Found::class.java)
        assertThat(LocationIntents.resultOf("android.intent.action.SEND", null, "just a note", false, "text/plain")).isEqualTo(GeoLinkResult.None)
    }

    @Test fun fileSharesAndOtherIntentsAreNotLocations() {
        // A file import (stream) with text/plain stays an import; so does a content: VIEW.
        assertThat(LocationIntents.resultOf("android.intent.action.SEND", null, "50.08, 14.42", true, "text/plain")).isNull()
        assertThat(LocationIntents.resultOf("android.intent.action.VIEW", "content://x/y.gpx", null, false, "application/gpx+xml")).isNull()
        assertThat(LocationIntents.resultOf("android.intent.action.VIEW", "fieldtick://find/abc", null, false, null)).isNull()
        assertThat(LocationIntents.resultOf(null, null, null, false, null)).isNull()
    }

    // ---- manifest ----
    private val manifest: Element by lazy {
        val f = listOf(File("src/main/AndroidManifest.xml"), File("app/src/main/AndroidManifest.xml")).first { it.exists() }
        DocumentBuilderFactory.newInstance().apply { isNamespaceAware = false }.newDocumentBuilder().parse(f).documentElement
    }

    private fun Element.kids(tag: String): List<Element> = (0 until childNodes.length).mapNotNull { childNodes.item(it) as? Element }.filter { it.tagName == tag }

    private class Filter(val actions: Set<String>, val categories: Set<String>, val schemes: Set<String>, val hosts: Set<String>, val mimes: Set<String>, val autoVerify: String)

    private fun filters(): List<Filter> {
        val activity = manifest.getElementsByTagName("activity").let { n -> (0 until n.length).map { n.item(it) as Element }.first { it.getAttribute("android:name") == ".MainActivity" } }
        return activity.kids("intent-filter").map { f ->
            val data = f.kids("data")
            Filter(
                f.kids("action").map { it.getAttribute("android:name") }.toSet(),
                f.kids("category").map { it.getAttribute("android:name") }.toSet(),
                data.map { it.getAttribute("android:scheme") }.filter { it.isNotEmpty() }.toSet(),
                data.map { it.getAttribute("android:host") }.filter { it.isNotEmpty() }.toSet(),
                data.map { it.getAttribute("android:mimeType") }.filter { it.isNotEmpty() }.toSet(),
                f.getAttribute("android:autoVerify"),
            )
        }
    }

    @Test fun geoSchemeViewFilterExists() {
        val geo = filters().filter { "geo" in it.schemes }
        assertThat(geo).hasSize(1)
        assertThat(geo.single().actions).containsExactly("android.intent.action.VIEW")
        assertThat(geo.single().categories).contains("android.intent.category.DEFAULT")
    }

    @Test fun textShareFilterExists() {
        assertThat(filters().any { "android.intent.action.SEND" in it.actions && "text/plain" in it.mimes }).isTrue()
    }

    @Test fun mapLinkFiltersAreNeverVerifiedAppLinksAndNotBrowsable() {
        val web = filters().filter { "https" in it.schemes }
        assertThat(web).isNotEmpty()
        val hosts = web.flatMap { it.hosts }.toSet()
        assertThat(hosts).containsAtLeast("mapy.cz", "mapy.com", "maps.app.goo.gl", "openstreetmap.org", "www.google.com")
        for (f in web) {
            assertThat(f.autoVerify).isEqualTo("false")
            assertThat(f.categories).doesNotContain("android.intent.category.BROWSABLE")
            assertThat(f.actions).containsExactly("android.intent.action.VIEW")
        }
    }

    @Test fun queriesNameTheMapApps() {
        val q = manifest.getElementsByTagName("queries").item(0) as Element
        val pkgs = q.kids("package").map { it.getAttribute("android:name") }
        assertThat(pkgs).containsAtLeast("com.google.android.apps.maps", "cz.seznam.mapy")
    }
}
